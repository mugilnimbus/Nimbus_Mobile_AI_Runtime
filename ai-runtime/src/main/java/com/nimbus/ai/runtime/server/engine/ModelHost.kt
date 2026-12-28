package com.nimbus.ai.runtime.server.engine

import android.app.ActivityManager
import android.content.Context
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import com.nimbus.ai.api.NimbusApi
import com.nimbus.ai.api.NimbusErrorCode
import com.nimbus.ai.runtime.InstalledModel
import com.nimbus.ai.runtime.control.EngineState
import com.nimbus.ai.runtime.inputs
import com.nimbus.ai.runtime.isEmbedding
import com.nimbus.ai.runtime.isRetiredPack
import com.nimbus.ai.runtime.servingModel
import com.nimbus.ai.runtime.server.control.RuntimeModelStore
import com.nimbus.ai.runtime.server.control.SettingsStore
import com.nimbus.ai.runtime.server.gate.ReplySchema
import com.nimbus.ai.runtime.server.lifecycle.idleUnloadReason
import com.nimbus.ai.runtime.server.lifecycle.memoryAllowsLoad
import com.nimbus.ai.runtime.server.lifecycle.memoryNeed
import com.nimbus.ai.runtime.server.lifecycle.phoneNeedsMemory
import com.nimbus.ai.runtime.server.Answer
import com.nimbus.ai.runtime.server.ServerFailure
import com.nimbus.ai.runtime.server.MediaKind
import com.nimbus.ai.runtime.server.ServerRequest
import com.nimbus.ai.runtime.server.ServerTurn
import com.nimbus.ai.runtime.server.TokenUsage
import com.nimbus.ai.runtime.server.lifecycle.thermalRefusal
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * The one model in memory: it loads it for a request, writes the answer and gives the memory back.
 * Each request brings its whole conversation. The last chat stays in the engine only to make its next turn faster.
 */
internal class ModelHost(
    private val context: Context,
    private val scope: CoroutineScope,
    private val models: RuntimeModelStore,
    private val settings: SettingsStore
) : AnswerEngine {
    private val engine = LiteRtTextEngine(context)
    private val use = Mutex()
    @Volatile private var running: ServerRequest? = null
    /** The person took access away, so the chat in memory must go. */
    @Volatile private var forgetChat = false
    @Volatile private var idleWatch: Job? = null
    private val connection = Any()
    private var appConnected = false
    private var screenOpen = false
    /** When the last app and the screen had left, or null while one of them is there. */
    @Volatile private var leftAt: Long? = SystemClock.elapsedRealtime()
    /** The model and the settings of the loaded engine. Other settings need a new load. */
    private var loadedAs: LoadChoice? = null

    /** Called after the model left memory, from any thread. */
    @Volatile var unloaded: () -> Unit = {}
    /** Called after [state] changed, from any thread. */
    @Volatile var changed: () -> Unit = {}
    /** The one place that says which model is in memory. */
    @Volatile var state = EngineState()
        private set
    val loaded: Boolean get() = engine.loaded
    val loadedModelId: String? get() = state.loadedId

    /** The context of the next request. */
    fun contextTokens(model: InstalledModel?): Int = settings.current.contextTokens.let { if (model == null) it else minOf(it, model.contextWindow) }

    /** The model that answers the next request. */
    fun chosenModel(): InstalledModel? = state.let { now -> servingModel(now.loadedId.takeIf { now.loadedByHand }, models.active(), models.installed()) }

    /** The person chose a default model, which ends the turn of a model that they loaded by hand. */
    fun defaultChosen() = update { it.copy(loadedByHand = false) }

    fun appsConnected(connected: Boolean) = connectionChanged { appConnected = connected }
    fun screenOpen(open: Boolean) = connectionChanged { screenOpen = open }

    private fun connectionChanged(change: () -> Unit) = synchronized(connection) {
        change()
        if (appConnected || screenOpen) leftAt = null else if (leftAt == null) leftAt = SystemClock.elapsedRealtime()
    }

    private fun update(change: (EngineState) -> EngineState) {
        state = change(state)
        changed()
    }

    /** Gives the memory back. False while an answer runs or a model loads. */
    fun unload(reason: String): Boolean {
        if (!use.tryLock()) return false
        try {
            release(reason)
        } finally {
            use.unlock()
        }
        return true
    }

    /** Drops the chat in memory now, or right after the answer that runs. */
    fun forgetChats() {
        forgetChat = true
        if (!use.tryLock()) return
        try {
            forgetIfAsked()
        } finally {
            use.unlock()
        }
    }

    private fun forgetIfAsked() {
        if (!forgetChat) return
        forgetChat = false
        engine.forget()
    }

    /** Runs [action] while the model [id] is not in use. False while an answer runs or a model loads. */
    fun withoutModel(id: String, action: () -> Unit): Boolean {
        if (!use.tryLock()) return false
        try {
            if (loadedModelId == id) release("Its file is being removed")
            action()
        } finally {
            use.unlock()
        }
        return true
    }

    /** Only while holding [use]. */
    private fun release(reason: String) {
        if (!engine.loaded) return
        engine.release()
        loadedAs = null
        Log.i(TAG, "Model unloaded: $reason")
        update { EngineState(lastUnload = reason) }
        unloaded()
    }

    /** Loads the model [id] for the person. It answers every request until it leaves memory. */
    suspend fun load(id: String) = use.withLock {
        idleWatch?.cancel()
        try {
            val model = models.installed().firstOrNull { it.id == id && !it.isEmbedding && !it.isRetiredPack }
                ?: throw ServerFailure(NimbusErrorCode.NO_MODEL, "That model is not installed")
            val nothing = ServerRequest(instructions = null, turns = listOf(ServerTurn.User("")))
            load(engineRequest(nothing, model), null)
            update { it.copy(loadedByHand = true) }
        } finally {
            watchIdle()
        }
    }

    override fun stop(request: ServerRequest) {
        if (running === request) engine.cancel()
    }

    override suspend fun answer(request: ServerRequest, output: AnswerOutput): Answer = use.withLock {
        idleWatch?.cancel()
        var complete = false
        try {
            forgetIfAsked()
            thermalRefusal(heat())?.let { throw it }
            val model = chosenModel() ?: throw ServerFailure(NimbusErrorCode.NO_MODEL, "No model is installed. Open Nimbus AI")
            requireInputs(request, model)
            val native = engineRequest(request, model)
            running = request
            load(native, output)
            if (!output.wanted) throw ServerFailure(NimbusErrorCode.INTERNAL, "The request already ended")
            output.started()
            val reply = write(native, output)
            reply.toolCalls.forEach { output.toolCall(it.callId, it.name, it.arguments) }
            if (reply.text.isBlank() && reply.toolCalls.isEmpty() && !reply.cutOff && output.wanted && request.turns.last() !is ServerTurn.ToolResult) {
                throw ServerFailure(NimbusErrorCode.ENGINE_FAILED, "The model gave an empty answer")
            }
            if (!reply.cutOff && output.wanted && request.responseSchema?.let { ReplySchema.matches(reply.text, it) } == false) {
                throw ServerFailure(NimbusErrorCode.ENGINE_FAILED, "The answer does not match response_schema")
            }
            complete = output.wanted
            Answer(
                finishReason = when { reply.toolCalls.isNotEmpty() -> Answer.TOOL_CALLS; reply.cutOff -> Answer.LENGTH; else -> Answer.STOP },
                usage = TokenUsage(reply.inputTokens, reply.cachedInputTokens, reply.outputTokens, reply.contextUsedTokens, native.profile.contextTokens, request.inputItems[reply.leftOut]),
                modelId = model.id,
                backend = reply.backend,
                readPerSecond = reply.readPerSecond,
                writtenPerSecond = reply.writtenPerSecond
            )
        } finally {
            running = null
            // After a stop or a failure, the chat in memory is not what the app has.
            if (!complete) engine.forget()
            forgetIfAsked()
            watchIdle()
        }
    }

    private suspend fun load(native: EngineRequest, output: AnswerOutput?) {
        val choice = LoadChoice(native.model.id, native.profile)
        if (loadedAs == choice) return
        // The other model leaves first, so its memory counts as free.
        release("Another model or setting was chosen")
        output?.loading(native.model.name)
        update { it.copy(loadingName = native.model.name) }
        try {
            if (!withContext(Dispatchers.IO) { models.intact(native.model) }) throw ServerFailure(NimbusErrorCode.NO_MODEL, "The file of ${native.model.name} was changed or removed. Open Models in Nimbus AI")
            requireMemory(native.model, native.profile.contextTokens)
            withContext(Dispatchers.Default) { engine.load(native, events) }
            loadedAs = choice
            update { it.copy(loadedId = native.model.id, loadingName = null) }
        } catch (error: Exception) {
            engine.release()
            update { EngineState(lastUnload = it.lastUnload) }
            unloaded()
            if (error is CancellationException || error is ServerFailure) throw error
            throw ServerFailure(NimbusErrorCode.MODEL_LOAD_FAILED, "${native.model.name} could not start on this phone")
        }
    }

    private suspend fun write(native: EngineRequest, output: AnswerOutput): EngineReply = try {
        withContext(Dispatchers.Default) {
            engine.generate(native, object : EngineOutput {
                override val wanted get() = output.wanted
                override fun text(value: String) = output.text(value)
                override fun reasoning(value: String) = output.reasoning(value)
            })
        }
    } catch (error: Exception) {
        if (error is CancellationException && output.wanted) throw error
        if (error is ServerFailure) throw error
        requiredTokens(error)?.let {
            throw ServerFailure(NimbusErrorCode.CONTEXT_EXCEEDED, "The conversation does not fit the context", requiredTokens = it, contextTokens = native.profile.contextTokens)
        }
        // LiteRT-LM's text can hold a part of the prompt, so only the type goes to the log.
        Log.w(TAG, "The engine stopped: ${error.javaClass.simpleName}")
        throw ServerFailure(NimbusErrorCode.ENGINE_FAILED, "The engine stopped during the answer")
    }

    private fun requireInputs(request: ServerRequest, model: InstalledModel) {
        val kinds = request.turns.filterIsInstance<ServerTurn.User>().flatMap { it.media }.map { it.kind }
        if (MediaKind.IMAGE in kinds && "image" !in model.inputs) throw ServerFailure(NimbusErrorCode.UNSUPPORTED_INPUT, "${model.name} cannot read images")
        if (MediaKind.AUDIO in kinds && "audio" !in model.inputs) throw ServerFailure(NimbusErrorCode.UNSUPPORTED_INPUT, "${model.name} cannot read audio")
    }

    private fun engineRequest(request: ServerRequest, model: InstalledModel): EngineRequest {
        val stored = settings.current
        val context = contextTokens(model)
        // Half of the context stays free for the conversation. Reasoning gives way before the answer does.
        val answer = request.maxOutputTokens.coerceAtMost(context / 2)
        return EngineRequest(
            model, models.fileFor(model), EngineProfile(model.capabilities, context, NimbusApi.MAX_ATTACHMENTS, stored.mtp, stored.backend),
            request.copy(maxOutputTokens = answer, reasoningTokens = request.reasoningTokens.coerceAtMost(context / 2 - answer)), stored.rolling
        )
    }

    private suspend fun requireMemory(model: InstalledModel, contextTokens: Int) {
        // The memory of a model that just left can take a moment to come back.
        repeat(MEMORY_CHECKS) { attempt ->
            val memory = memory() ?: return
            if (memoryAllowsLoad(memory.availMem, memory.lowMemory, memoryNeed(model, contextTokens))) return
            if (attempt < MEMORY_CHECKS - 1) delay(500)
        }
        throw ServerFailure(NimbusErrorCode.NOT_ENOUGH_MEMORY, "The phone has too little free memory for ${model.name}. Close other apps")
    }

    private fun watchIdle() {
        idleWatch?.cancel()
        idleWatch = watch({ engine.loaded }, { state.loadedByHand }, ::unload)
    }

    /** Ends an idle model with [unload] as soon as a rule says so. The embedding model follows the same rules. */
    fun watch(loaded: () -> Boolean, byHand: () -> Boolean, unload: (String) -> Boolean): Job = scope.launch {
        val since = SystemClock.elapsedRealtime()
        var mostAvailable = 0L
        while (loaded()) {
            delay(5_000)
            val memory = memory()
            mostAvailable = maxOf(mostAvailable, memory?.availMem ?: 0)
            val short = memory != null && phoneNeedsMemory(memory.availMem, mostAvailable, memory.lowMemory)
            val now = SystemClock.elapsedRealtime()
            val reason = idleUnloadReason(now - since, settings.current.idleMinutes, short, leftAt?.takeIf { !byHand() }?.let { now - it }) ?: continue
            if (unload(reason)) return@launch
        }
    }

    private fun memory(): ActivityManager.MemoryInfo? = runCatching {
        ActivityManager.MemoryInfo().also(context.getSystemService(ActivityManager::class.java)::getMemoryInfo)
    }.getOrNull()

    private fun heat(): Int = runCatching { context.getSystemService(PowerManager::class.java).currentThermalStatus }.getOrDefault(PowerManager.THERMAL_STATUS_NONE)

    private val events = object : EngineEvents {
        override fun log(message: String) { Log.i(TAG, message.take(120)) }
        override fun loaded(backend: String, milliseconds: Long) {
            Log.i(TAG, "Model loaded on $backend in $milliseconds ms")
            update { it.copy(backend = backend, loadMs = milliseconds) }
        }
    }

    private data class LoadChoice(val modelId: String, val profile: EngineProfile)

    private companion object {
        const val TAG = "NimbusServer"
        const val MEMORY_CHECKS = 4
    }
}

/** The exact length that LiteRT-LM gives when it refuses a conversation, or null for any other error. */
internal fun requiredTokens(error: Throwable): Int? = generateSequence(error) { it.cause }.take(5)
    .firstNotNullOfOrNull { tooLong.find(it.message.orEmpty())?.groupValues?.get(1)?.toIntOrNull() }

private val tooLong = Regex("""maximum number of tokens allowed: (\d+) >= \d+""")

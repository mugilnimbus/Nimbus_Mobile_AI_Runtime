package com.nimbus.ai.runtime.server.embed

import android.app.ActivityManager
import android.content.Context
import android.util.Log
import com.google.ai.edge.litertlm.Backend
import com.google.ai.edge.litertlm.EmbeddingEngine
import com.google.ai.edge.litertlm.EmbeddingEngineConfig
import com.google.ai.edge.litertlm.EmbeddingOptions
import com.google.ai.edge.litertlm.InputData
import com.nimbus.ai.api.NimbusErrorCode
import com.nimbus.ai.runtime.InstalledModel
import com.nimbus.ai.runtime.RuntimeBackend
import com.nimbus.ai.runtime.isEmbedding
import com.nimbus.ai.runtime.isRetired
import com.nimbus.ai.runtime.runtimeBackendOrder
import com.nimbus.ai.runtime.server.EmbeddingRequest
import com.nimbus.ai.runtime.server.MediaKind
import com.nimbus.ai.runtime.server.ServerFailure
import com.nimbus.ai.runtime.server.ServerTurn
import com.nimbus.ai.runtime.server.control.RuntimeModelStore
import com.nimbus.ai.runtime.server.control.SettingsStore
import com.nimbus.ai.runtime.server.control.embeddingCache
import com.nimbus.ai.runtime.server.engine.SearchGpuCrashGuard
import com.nimbus.ai.runtime.server.engine.gpuAllowedOrder
import com.nimbus.ai.runtime.server.gate.EventStream
import com.nimbus.ai.runtime.server.queue.Work
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Turns texts, pictures and sound into vectors for search on the phone. Text and sound run on the CPU. Pictures run on
 * the GPU, where one takes a quarter of the time. The model loads with the first request, and its parts for pictures
 * and sound load with the first request that needs them.
 *
 * @param watchIdle starts the rules that end an idle model: is it loaded, and how to unload it.
 */
internal class EmbeddingHost(
    private val context: Context,
    private val models: RuntimeModelStore,
    private val settings: SettingsStore,
    private val watchIdle: (() -> Boolean, (String) -> Boolean) -> Job
) {
    /** What is in memory. Another model, a new kind of media or another setting needs a new load. */
    private data class Parts(val id: String, val media: Set<MediaKind>, val backend: RuntimeBackend)

    private val use = Mutex()
    @Volatile private var engine: EmbeddingEngine? = null
    private var loaded: Parts? = null
    private var idle: Job? = null
    private val gpu = SearchGpuCrashGuard(context)

    /** Called after the model left memory, from any thread. */
    @Volatile var unloaded: () -> Unit = {}
    /** Called after [isLoaded] changed, from any thread. */
    @Volatile var changed: () -> Unit = {}
    val isLoaded: Boolean get() = engine != null

    fun installedModel(): InstalledModel? = models.installed().firstOrNull { it.isEmbedding && !it.isRetired }

    suspend fun embed(request: EmbeddingRequest, events: EventStream) = use.withLock {
        idle?.cancel()
        try {
            val model = installedModel() ?: throw ServerFailure(NimbusErrorCode.NO_MODEL, "No embedding model is installed. Open Models in Nimbus AI")
            withContext(Dispatchers.Default) {
                val engine = engineFor(model, request.inputs.flatMap { it.media }.map { it.kind }.toSet(), events)
                if (events.isFinished) return@withContext
                events.started()
                val options = EmbeddingOptions(true, true, request.dimensions)
                request.inputs.forEachIndexed { index, input ->
                    // The library cannot stop inside one input.
                    if (events.isFinished) return@withContext
                    val vector = try {
                        engine.computeEmbedding(parts(input), options).embedding
                    } catch (error: Exception) {
                        val tokens = tooManyTokens(error) ?: throw error
                        throw ServerFailure(NimbusErrorCode.INPUT_TOO_LARGE, "Input $index has $tokens tokens. The limit is $MAX_INPUT_TOKENS", requiredTokens = tokens, contextTokens = MAX_INPUT_TOKENS)
                    }
                    events.embedding(index, vector)
                }
                events.embedded(model.id, request.dimensions)
            }
        } finally {
            gpu.clearAttempt()
            idle = watchIdle({ isLoaded }, ::unload)
        }
    }

    /** The attachments come first, as in a message to the chat model. */
    private fun parts(input: ServerTurn.User): List<InputData> = input.media.map { part ->
        val bytes = checkNotNull(part.data?.bytes) { "An attachment has no content" }
        if (part.kind == MediaKind.IMAGE) InputData.Image(bytes) else InputData.Audio(bytes)
    } + listOfNotNull(input.text.takeIf { it.isNotBlank() }?.let(InputData::Text))

    private fun engineFor(model: InstalledModel, media: Set<MediaKind>, events: EventStream): EmbeddingEngine {
        val old = loaded?.takeIf { it.id == model.id }
        val wanted = Parts(model.id, old?.media.orEmpty() + media, settings.current.backend)
        // A crash of the GPU driver ends the process, so each request with pictures leaves a mark while it runs.
        val automatic = wanted.backend == RuntimeBackend.AUTO
        val blocked = automatic && gpu.consumeCrashMark()
        if (automatic && !blocked && MediaKind.IMAGE in media) gpu.markAttempt()
        engine?.takeIf { loaded == wanted }?.let { return it }
        release("Another model, setting or kind of input was needed")
        events.loading(model.name)
        val file = models.fileFor(model)
        if (!models.intact(model)) throw ServerFailure(NimbusErrorCode.NO_MODEL, "The file of ${model.name} was changed or removed. Open Models in Nimbus AI")
        val memory = ActivityManager.MemoryInfo().also(context.getSystemService(ActivityManager::class.java)::getMemoryInfo)
        if (memory.lowMemory) throw ServerFailure(NimbusErrorCode.NOT_ENOUGH_MEMORY, "The phone has too little free memory for ${model.name}. Close other apps")
        val cache = embeddingCache(context).apply { mkdirs() }
        val pictures = MediaKind.IMAGE in wanted.media
        val order = if (pictures) gpuAllowedOrder(runtimeBackendOrder(wanted.backend, model.capabilities), blocked) else listOf(RuntimeBackend.CPU)
        for (choice in order) {
            val created = EmbeddingEngine(EmbeddingEngineConfig(
                modelPath = file.absolutePath,
                backend = Backend.CPU(),
                visionBackend = if (!pictures) null else if (choice == RuntimeBackend.GPU) Backend.GPU() else Backend.CPU(),
                audioBackend = if (MediaKind.AUDIO in wanted.media) Backend.CPU() else null,
                cacheDir = cache.absolutePath,
                maxInputLength = MAX_INPUT_TOKENS,
                visionTokensPerImage = PICTURE_TOKENS.takeIf { pictures },
                minVisionTokensPerImage = PICTURE_TOKENS.takeIf { pictures }
            ))
            try {
                created.initialize()
            } catch (error: Exception) {
                runCatching { created.close() }
                if (error is CancellationException) throw error
                Log.w(TAG, "The embedding model did not load on ${choice.name}: ${error.javaClass.simpleName}")
                continue
            }
            Log.i(TAG, "Embedding model loaded" + wanted.media.joinToString("") { " +${it.name}" } + if (pictures) " on ${choice.name}" else "")
            engine = created
            loaded = wanted
            changed()
            return created
        }
        throw ServerFailure(NimbusErrorCode.MODEL_LOAD_FAILED, "${model.name} could not start on this phone")
    }

    /** Gives the memory back. False while a request runs. */
    fun unload(reason: String): Boolean = whileFree { release(reason) }

    /** Runs [action] while the model [id] is not in use. False while a request runs. */
    fun withoutModel(id: String, action: () -> Unit): Boolean = whileFree {
        if (loaded?.id == id) release("Its file is being removed")
        action()
    }

    private fun whileFree(action: () -> Unit): Boolean {
        if (!use.tryLock()) return false
        try { action() } finally { use.unlock() }
        return true
    }

    /** Only while holding [use]. */
    private fun release(reason: String) {
        val old = engine ?: return
        engine = null
        loaded = null
        runCatching { old.close() }
        Log.i(TAG, "Embedding model unloaded: $reason")
        unloaded()
        changed()
    }

    companion object {
        const val MAX_INPUT_TOKENS = 2_048
        /** The most that the model file supports. */
        private const val PICTURE_TOKENS = 140
        private const val TAG = "NimbusServer"
    }
}

/** The exact length that LiteRT-LM gives when it refuses an input, or null for any other error. */
internal fun tooManyTokens(error: Throwable): Int? = tooLong.find(error.message.orEmpty())?.groupValues?.get(1)?.toIntOrNull()

private val tooLong = Regex("""Input sequence length \((\d+)\) exceeds""")

internal class EmbeddingWork(private val host: EmbeddingHost, private val request: EmbeddingRequest) : Work {
    override val background get() = request.background
    override val timeoutMs get() = request.timeoutMs
    override suspend fun run(events: EventStream) = host.embed(request, events)
    /** The host looks at the ending of the request before each input. */
    override fun stop() = Unit
}

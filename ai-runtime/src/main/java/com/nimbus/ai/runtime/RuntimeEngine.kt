package com.nimbus.ai.runtime

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.ComponentCallbacks2
import android.content.Context
import android.os.Build
import android.os.PowerManager
import android.os.SystemClock
import com.nimbus.ai.contract.InferenceProtocol
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.Closeable
import java.io.File
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.util.ArrayDeque
import java.util.concurrent.atomic.AtomicInteger

/**
 * The session layer: sessions, history, limits, metrics and the engine router. It never talks
 * to an inference library itself; each engine is a [TextEngine] adapter. Every API entry point
 * (the Binder service, the HTTP endpoint and the built-in chat) uses this class.
 */
class RuntimeEngine(private val context: Context) : Closeable {
    private data class SessionRecord(
        val config: RuntimeSessionConfig,
        var state: String = InferenceProtocol.SESSION_OPEN,
        var activeRequestId: String? = null,
        /** The engine writing the active request, for cancellation. */
        var activeEngine: TextEngine? = null,
        var messageCount: Int = 0,
        var estimatedContextTokens: Int = estimatedTokenCount(config.systemPrompt.length),
        val history: ArrayDeque<RuntimeHistoryMessage> = ArrayDeque(),
        /** Changes whenever [history] is rewritten instead of appended to. */
        var historyRevision: Long = 0,
        /** Leading turns that compaction keeps, such as a client's background facts. */
        var pinnedTurns: Int = 0,
        val completedRequestIds: ArrayDeque<String> = ArrayDeque(),
        /** Set when a user message fits only after the retained history is compacted. */
        var compactBeforeNextRequest: Boolean = false,
    )

    /** The model that answers every request now: the loaded model, or the default model. See [servingModel]. */
    fun servingModel(store: RuntimeModelStore = RuntimeModelStore(context), installed: List<InstalledModel> = store.installed()): InstalledModel? =
        servingModel(_metrics.value.loadedModelId, store.active(), installed)

    /**
     * The context each new chat gets now: the setting, or the NPU's smaller context when the serving
     * model's text runs on the NPU. Status reports it, so apps size their requests to it.
     */
    fun servingContextTokens(store: RuntimeModelStore = RuntimeModelStore(context), settings: RuntimeSettings = RuntimeSettingsStore(context).load()): Int {
        val model = servingModel(store)
        val onNpu = model != null && store.npuPackFor(model) != null &&
            runsOnNpu(settings.backend, packInstalled = true, npuCrashed = NpuCrashGuard(context).knownUnsafe(), hasMedia = false, schemaExpressible = true)
        return servingContextTokens(settings.contextTokens, npuContextTokens.takeIf { onNpu })
    }

    private val engineMutex = Mutex()
    private val sessionLock = Any()
    private val sessions = linkedMapOf<RuntimeSessionKey, SessionRecord>()
    /** Sessions removed to make room; their native state is dropped at the next engine step. */
    private val evicted = mutableListOf<SessionRecord>()
    private val liteRt = LiteRtTextEngine(context)
    private val npu = NpuTextEngine(context, ::draftFor)
    /** Runs the NPU where [npu] cannot, until [npu] covers every phone it does. */
    private val genieX = GenieXTextEngine(context, ::draftFor)
    private val engines: List<TextEngine> = listOf(npu, genieX, liteRt)

    private fun draftFor(model: InstalledModel): File? = RuntimeModelStore(context).run { npuPackFor(model)?.let(::companionFor) }
    /** Only one: a turn that fails on [npu], such as a chat too long for it, moves to the GPU and not to GenieX, which drops part of a long chat without an error. */
    private fun npuEngine(): TextEngine = if (npu.available) npu else genieX
    private val npuContextTokens: Int get() = if (npu.available) NIMBUS_NPU_CONTEXT_TOKENS else GENIEX_NPU_CONTEXT_TOKENS

    private fun SessionRecord.profile() = EngineProfile(
        capabilities = config.capabilities,
        contextTokens = config.settings.contextTokens,
        maxImages = config.settings.maxImages,
        mtp = config.settings.enableMtp
    )
    private val requestsInEngineOrQueue = AtomicInteger(0)
    private val _metrics = MutableStateFlow(RuntimeMetrics())
    val metrics: StateFlow<RuntimeMetrics> = _metrics.asStateFlow()

    fun openSession(config: RuntimeSessionConfig): RuntimeSessionStatus = synchronized(sessionLock) {
        sessions[config.key]?.let { existing ->
            if (existing.config != config) {
                throw RuntimeSessionException("SESSION_CONFLICT", "That session ID is already open with different configuration")
            }
            return@synchronized existing.snapshot(created = false)
        }
        // An app that died or was reinstalled cannot close its sessions, so it may reclaim its own oldest idle one.
        val owned = sessions.filterKeys { it.ownerUid == config.key.ownerUid }
        if (owned.size >= config.settings.maxSessionsPerClient || sessions.size >= config.settings.maxOpenSessions) {
            oldestIdleSession(owned.map { (key, record) -> key to (record.activeRequestId == null) })?.let { key ->
                sessions.remove(key)?.let { record -> record.state = InferenceProtocol.SESSION_CLOSED; evicted += record }
            }
        }
        if (sessions.count { it.key.ownerUid == config.key.ownerUid } >= config.settings.maxSessionsPerClient ||
            sessions.size >= config.settings.maxOpenSessions
        ) {
            throw RuntimeSessionException("SESSION_LIMIT", "Close an existing inference session before opening another")
        }
        log("${config.clientName} opened a chat: ${config.contextLimit} tokens of context, ${config.settings.maxOutputTokens} for each reply")
        SessionRecord(config).also { sessions[config.key] = it }.snapshot(created = true)
    }

    /**
     * Gives a new session the earlier turns of a stateless chat request. Roles are "user" and "model".
     * Allowed only before the session's first message.
     */
    fun seedHistory(key: RuntimeSessionKey, turns: List<Pair<String, String>>) =
        seedTurns(key, turns.map { (role, text) -> RuntimeHistoryMessage(role, text) }, pinnedTurns = 0)

    /**
     * Gives a new session its earlier turns, with tool calls and tool results. With [pinned],
     * compaction keeps these turns, so a client's background facts stay in the chat.
     */
    internal fun seedTurns(key: RuntimeSessionKey, turns: List<RuntimeHistoryMessage>, pinnedTurns: Int) = synchronized(sessionLock) {
        val record = sessions[key] ?: throw RuntimeSessionException("SESSION_NOT_FOUND", "The inference session is not open")
        if (record.history.isNotEmpty() || record.messageCount > 0) throw RuntimeSessionException("SESSION_BUSY", "History can be set only before the first message")
        turns.forEach(record.history::addLast)
        record.pinnedTurns = pinnedTurns.coerceIn(0, turns.size)
        record.estimatedContextTokens += estimatedTokenCount(turns.sumOf { it.characters })
    }

    /** Adds turns to an idle session without a reply, such as all but the last of several tool results. */
    internal fun appendTurns(key: RuntimeSessionKey, messages: List<RuntimeSessionMessage>) = synchronized(sessionLock) {
        val record = sessions[key] ?: throw RuntimeSessionException("SESSION_NOT_FOUND", "The inference session is not open")
        if (record.activeRequestId != null) throw RuntimeSessionException("SESSION_BUSY", "This session is already generating a response")
        messages.forEach { message ->
            val turn = historyTurn(record, message)
            record.history.addLast(turn)
            record.estimatedContextTokens += estimatedTokenCount(turn.characters)
        }
    }

    fun sessionStatus(key: RuntimeSessionKey): RuntimeSessionStatus = synchronized(sessionLock) {
        sessions[key]?.snapshot() ?: throw RuntimeSessionException("SESSION_NOT_FOUND", "The inference session is not open")
    }

    /** Open sessions per client name, for the Apps screen. */
    fun sessionsByClient(): Map<String, Int> = synchronized(sessionLock) { sessions.values.groupingBy { it.config.clientName }.eachCount() }

    /** Every open app conversation with the model that answers it, and the engine when that model is loaded. */
    fun openChats(): List<OpenChat> {
        val serving = servingModel()
        val metrics = _metrics.value
        val engine = metrics.backend.takeIf { serving != null && metrics.loadedModelId == serving.id && it != "Not loaded" }
        return synchronized(sessionLock) {
            sessions.values.map { record -> OpenChat(record.config.clientName, serving?.name ?: "No model", engine) }
        }
    }

    fun openSessionCount(): Int = synchronized(sessionLock) { sessions.size }

    fun openSessionCount(ownerUid: Int): Int = synchronized(sessionLock) { sessions.keys.count { it.ownerUid == ownerUid } }

    fun hasOpenSessions(): Boolean = synchronized(sessionLock) { sessions.isNotEmpty() }

    suspend fun sendSessionMessage(
        key: RuntimeSessionKey,
        message: RuntimeSessionMessage,
        onDelta: (String) -> Unit = {}
    ): RuntimeGenerationResult {
        thermalRefusal(thermalStatus())?.let { throw it }
        idleUnloadJob?.cancel()
        reserveRequest(key, message)
        val settings = synchronized(sessionLock) { sessions[key]?.config?.settings }
            ?: throw RuntimeSessionException("SESSION_NOT_FOUND", "The inference session was closed")
        val admitted = requestsInEngineOrQueue.incrementAndGet()
        if (admitted > settings.maxQueuedRequests + 1) {
            requestsInEngineOrQueue.decrementAndGet()
            abandonRequest(key, message.requestId, restartRequired = false)
            throw RuntimeSessionException("QUEUE_FULL", "The inference queue is full; retry after another request finishes")
        }
        var enteredModel = false
        val started = System.currentTimeMillis()
        try {
            return engineMutex.withLock {
                closeEvicted()
                val record = synchronized(sessionLock) {
                    sessions[key] ?: throw RuntimeSessionException("SESSION_NOT_FOUND", "The inference session was closed")
                }
                val store = RuntimeModelStore(context)
                val installed = store.installed()
                val model = servingModel(store, installed)
                    ?: throw RuntimeSessionException("MODEL_NOT_READY", "Choose a default model in Nimbus AI")
                validateAttachments(model, record.config.capabilities, message.attachments)
                update(RuntimePhase.LOADING, "Loading ${model.name}", model.name)
                val profile = synchronized(sessionLock) {
                    sharedEngineProfile(
                        requesting = record.profile(),
                        others = sessions.values.filter { it !== record }.map { it.profile() },
                        loaded = liteRt.loadedProfile?.takeIf { liteRt.loadedModelId == model.id }
                    )
                }
                if (record.compactBeforeNextRequest) compact(record)
                val turn = synchronized(sessionLock) { historyTurn(record, message) }
                val pack = store.npuPackFor(model)
                val grammar = record.config.settings.responseSchema?.let(JsonSchemaGrammar::toGbnf)
                val npuGuard = NpuCrashGuard(context)
                val useNpu = runsOnNpu(
                    choice = record.config.settings.backend,
                    packInstalled = pack != null,
                    npuCrashed = npuGuard.consumeCrashMark(),
                    hasMedia = message.attachments.any { it.capability == ModelCapability.VISION || it.capability == ModelCapability.AUDIO },
                    schemaExpressible = (record.config.settings.responseSchema == null || grammar != null || record.config.tools.isNotEmpty()) &&
                        !record.config.settings.thinkingEnabled
                ) && synchronized(sessionLock) {
                    // A chat opened with a larger context stays on LiteRT-LM once it outgrows the NPU's context.
                    sessionContextHasCapacity(record.estimatedContextTokens, message.content.length, record.config.settings.maxOutputTokens, npuContextTokens)
                }
                val route = listOfNotNull(pack?.takeIf { useNpu }?.let { npuEngine() to store.fileFor(it) }, liteRt to store.fileFor(model))
                if (record.config.settings.backend == RuntimeBackend.NPU && !useNpu) log("This request needs the GPU engine")
                var reply: EngineReply? = null
                val visible = StringBuilder()
                for ((index, step) in route.withIndex()) {
                    val (engine, file) = step
                    // One engine at a time keeps memory low: the NPU model and the LiteRT-LM model never load together.
                    engines.filter { it !== engine && it.loaded }.forEach { other -> other.release(); log("${other.label} engine released for the ${engine.label} engine") }
                    val request = synchronized(sessionLock) {
                        EngineRequest(
                            session = key, model = model, modelFile = file, settings = record.config.settings,
                            profile = if (engine !== liteRt) profile.copy(contextTokens = minOf(profile.contextTokens, npuContextTokens)) else profile,
                            systemPrompt = record.config.systemPrompt, tools = record.config.tools, history = record.history.toList(),
                            historyRevision = record.historyRevision, turn = turn, attachments = message.attachments, grammar = grammar
                        )
                    }
                    val isNpu = engine !== liteRt
                    if (isNpu) npuGuard.markAttempt()
                    synchronized(sessionLock) { record.activeEngine = engine }
                    update(RuntimePhase.GENERATING, "Generating response", model.name)
                    enteredModel = true
                    var lastMetricsAt = 0L
                    val attempt = runCatching {
                        withContext(Dispatchers.Default) {
                            engine.generate(request, events(model)) { chunk ->
                                visible.append(chunk)
                                onDelta(chunk)
                                val now = SystemClock.elapsedRealtime()
                                if (now - lastMetricsAt >= METRICS_UPDATE_INTERVAL_MS) {
                                    updateProgress(visible.length, started)
                                    lastMetricsAt = now
                                }
                            }
                        }
                    }
                    if (isNpu) npuGuard.clearAttempt()
                    val failure = attempt.exceptionOrNull()
                    if (failure == null) { reply = attempt.getOrThrow(); break }
                    // A failed NPU turn that wrote nothing falls back to the next engine.
                    if (failure is CancellationException || visible.isNotEmpty() || index == route.lastIndex) throw failure
                    engine.release()
                    log("${engine.label} answer failed; ${failure.message ?: "error"}. Using the ${route[index + 1].first.label} engine")
                }
                val answer = reply!!
                // After a tool result an empty reply is the model ending its turn: the tool already did the work.
                if (answer.text.isBlank() && answer.toolCalls.isEmpty() && !turn.isNativeToolResult) {
                    throw RuntimeSessionException("EMPTY_RESPONSE", "The model returned an empty response")
                }
                completeRequest(record, message, turn, answer)
                scheduleIdleUnload(record.config.settings.idleUnloadMinutes)
                val elapsed = System.currentTimeMillis() - started
                val outputTokens = answer.outputTokens ?: estimatedTokenCount(answer.text.length)
                _metrics.value = _metrics.value.copy(
                    phase = RuntimePhase.READY,
                    currentTask = "Ready",
                    backend = answer.backend,
                    generationMilliseconds = elapsed,
                    promptTokens = answer.promptTokens ?: estimatedTokenCount(record.config.systemPrompt.length + record.history.sumOf { it.characters }),
                    outputTokens = outputTokens,
                    prefillTokensPerSecond = answer.prefillTokensPerSecond,
                    decodeTokensPerSecond = answer.decodeTokensPerSecond.takeIf { it > 0 } ?: (outputTokens * 1000.0 / elapsed.coerceAtLeast(1)),
                    completedRequests = _metrics.value.completedRequests + 1,
                    lastError = null
                ).logged("Response completed for ${record.config.clientName} on ${answer.backend}" +
                    (if (answer.toolCalls.isNotEmpty()) " with ${answer.toolCalls.size} tool call(s)" else "") +
                    (if (answer.reusedPromptTokens > 0) " (${answer.reusedPromptTokens} prompt tokens reused)" else ""))
                RuntimeGenerationResult(
                    text = answer.text.trim(),
                    backend = answer.backend,
                    modelId = model.id,
                    modelName = model.name,
                    promptTokens = _metrics.value.promptTokens,
                    outputTokens = outputTokens,
                    estimatedContextTokens = record.estimatedContextTokens,
                    contextLimit = record.config.contextLimit,
                    generationMilliseconds = elapsed,
                    toolCalls = answer.toolCalls,
                    cachedPromptTokens = answer.reusedPromptTokens
                )
            }
        } catch (cancelled: CancellationException) {
            abandonRequest(key, message.requestId, restartRequired = false)
            _metrics.value = _metrics.value.copy(phase = RuntimePhase.READY, currentTask = "Cancelled").logged("Request cancelled")
            throw cancelled
        } catch (memory: OutOfMemoryError) {
            abandonRequest(key, message.requestId, restartRequired = true)
            invalidateEverySession()
            releaseEngines()
            val error = RuntimeSessionException(
                "OUT_OF_MEMORY",
                "This model exhausted the phone's available memory. Close other apps, reduce the context, or choose a smaller model."
            )
            _metrics.value = _metrics.value.copy(
                phase = RuntimePhase.ERROR,
                currentTask = "Not enough memory",
                failedRequests = _metrics.value.failedRequests + 1,
                lastError = error.message
            ).logged("Error: ${error.message}")
            throw error
        } catch (error: Throwable) {
            abandonRequest(key, message.requestId, restartRequired = enteredModel)
            _metrics.value = _metrics.value.copy(
                phase = RuntimePhase.ERROR,
                currentTask = "Generation failed",
                failedRequests = _metrics.value.failedRequests + 1,
                lastError = error.message
            ).logged("Error: ${error.message ?: error.javaClass.simpleName}")
            throw error
        } finally {
            synchronized(sessionLock) { sessions[key]?.activeEngine = null }
            requestsInEngineOrQueue.decrementAndGet()
        }
    }

    fun cancelSessionRequest(key: RuntimeSessionKey, requestId: String): Boolean = synchronized(sessionLock) {
        val record = sessions[key]?.takeIf { it.activeRequestId == requestId } ?: return@synchronized false
        record.activeEngine?.cancel(key) ?: return@synchronized false
        true
    }

    suspend fun closeSession(key: RuntimeSessionKey): RuntimeSessionStatus {
        val record = synchronized(sessionLock) {
            sessions.remove(key) ?: return RuntimeSessionStatus(
                sessionId = key.sessionId,
                clientName = "",
                state = InferenceProtocol.SESSION_CLOSED,
                messageCount = 0,
                estimatedContextTokens = 0
            )
        }
        record.activeEngine?.cancel(key)
        engineMutex.withLock {
            closeEvicted()
            engines.forEach { it.forget(key) }
            record.state = InferenceProtocol.SESSION_CLOSED
            if (!hasOpenSessions() && !RuntimeSettingsStore(context).load().keepWarm) releaseEngines()
        }
        return record.snapshot()
    }

    private val lifecycleScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    @Volatile private var idleUnloadJob: Job? = null

    private fun thermalStatus(): Int =
        if (android.os.Build.VERSION.SDK_INT < 29) PowerManager.THERMAL_STATUS_NONE else runCatching { (context.getSystemService(Context.POWER_SERVICE) as PowerManager).currentThermalStatus }.getOrDefault(PowerManager.THERMAL_STATUS_NONE)

    private fun scheduleIdleUnload(minutes: Int) {
        if (minutes <= 0) return
        idleUnloadJob?.cancel()
        idleUnloadJob = lifecycleScope.launch {
            delay(minutes * 60_000L)
            releaseEngineIfIdle("No requests for $minutes min")
        }
    }

    /**
     * Unloads the engines when no request runs. Sessions stay open and keep their history;
     * the next message reloads an engine and rebuilds its native state.
     */
    suspend fun releaseEngineIfIdle(reason: String): Boolean {
        if (requestsInEngineOrQueue.get() > 0 || !engineMutex.tryLock()) return false
        try {
            if (engines.none { it.loaded } || requestsInEngineOrQueue.get() > 0) return false
            closeEvicted()
            releaseEngines()
            _metrics.value = _metrics.value.copy(phase = RuntimePhase.IDLE, backend = "Not loaded", currentTask = "Engine unloaded").logged("Engine unloaded: $reason")
            return true
        } finally {
            engineMutex.unlock()
        }
    }

    /** Starts [closeSessionsOwnedBy] in the process scope, which outlives the bound service. */
    fun closeSessionsOwnedByLater(ownerUid: Int) {
        lifecycleScope.launch { closeSessionsOwnedBy(ownerUid) }
    }

    /** Closes every session of an app whose process died. */
    suspend fun closeSessionsOwnedBy(ownerUid: Int): Int {
        val keys = synchronized(sessionLock) { sessions.keys.filter { it.ownerUid == ownerUid } }
        keys.forEach { closeSession(it) }
        if (keys.isNotEmpty()) _metrics.value = _metrics.value.logged("Closed ${keys.size} session(s) of an app that stopped")
        return keys.size
    }

    /** Call only while holding [engineMutex]. */
    private fun closeEvicted() {
        val records = synchronized(sessionLock) { evicted.toList().also { evicted.clear() } }
        records.forEach { record -> engines.forEach { it.forget(record.config.key) } }
    }

    /** Runtime model/profile changes are safe only when every client explicitly closed its session. */
    /**
     * Loads [id] into memory, in place of any loaded model; from then on it answers every request.
     * Only one model is ever in memory. Waits for a running answer to finish first. Open sessions
     * keep their history and continue on this model. Idle unloading applies as for any load.
     */
    suspend fun load(id: String): InstalledModel = engineMutex.withLock {
        val store = RuntimeModelStore(context)
        val model = store.installed().firstOrNull { it.id == id && !it.isNpuPack && !it.isEmbedding }
            ?: throw RuntimeSessionException("MODEL_NOT_READY", "That model is not installed")
        closeEvicted()
        releaseEngines()
        val settings = RuntimeSettingsStore(context).load()
        val pack = store.npuPackFor(model)
        val npuGuard = NpuCrashGuard(context)
        val useNpu = pack != null && runsOnNpu(settings.backend, packInstalled = true, npuCrashed = npuGuard.consumeCrashMark(), hasMedia = false, schemaExpressible = true)
        val engine = if (useNpu) npuEngine() else liteRt
        val request = EngineRequest(
            session = RuntimeSessionKey(-1, "load"), model = model, modelFile = store.fileFor(if (useNpu) pack!! else model),
            profile = EngineProfile(setOf(ModelCapability.TEXT), servingContextTokens(settings.contextTokens, npuContextTokens.takeIf { useNpu }), settings.maxImages, settings.enableMtp),
            settings = settings, systemPrompt = "", tools = emptyList(), history = emptyList(), historyRevision = 0,
            turn = RuntimeHistoryMessage(InferenceProtocol.ROLE_USER, ""), attachments = emptyList(), grammar = null
        )
        update(RuntimePhase.LOADING, "Loading ${model.name}", model.name)
        if (useNpu) npuGuard.markAttempt()
        try {
            withContext(Dispatchers.Default) {
                try {
                    engine.preload(request, events(model))
                } catch (failure: RuntimeSessionException) {
                    if (engine !== npu || npu.available) throw failure
                    log("${failure.message}. Using GenieX")
                    genieX.preload(request.copy(profile = request.profile.copy(contextTokens = servingContextTokens(settings.contextTokens, npuContextTokens))), events(model))
                }
            }
        } catch (failure: Throwable) {
            releaseEngines()
            update(RuntimePhase.IDLE, "Could not load ${model.name}", model.name)
            throw failure
        } finally {
            if (useNpu) npuGuard.clearAttempt()
        }
        update(RuntimePhase.IDLE, "${model.name} loaded", model.name)
        scheduleIdleUnload(settings.idleUnloadMinutes)
        model
    }

    /** Frees the loaded model now; the default model answers the next request. False while an answer runs. */
    suspend fun unload(): Boolean = releaseEngineIfIdle("Unloaded by you")

    suspend fun releaseForReconfiguration(): Boolean = engineMutex.withLock {
        closeEvicted()
        if (hasOpenSessions()) return@withLock false
        releaseEngines()
        _metrics.value = _metrics.value.copy(phase = RuntimePhase.IDLE, backend = "Not loaded", currentTask = "Engine released")
        true
    }

    private fun reserveRequest(key: RuntimeSessionKey, message: RuntimeSessionMessage) = synchronized(sessionLock) {
        val record = sessions[key] ?: throw RuntimeSessionException("SESSION_NOT_FOUND", "The inference session is not open")
        if (record.state == InferenceProtocol.SESSION_RESTART_REQUIRED) {
            throw RuntimeSessionException("SESSION_RESTART_REQUIRED", "Close and reopen this session before sending another message")
        }
        if (record.activeRequestId != null) throw RuntimeSessionException("SESSION_BUSY", "This session is already generating a response")
        if (message.requestId in record.completedRequestIds) throw RuntimeSessionException("DUPLICATE_REQUEST", "That request was already completed")
        fun fits(currentTokens: Int) = sessionContextHasCapacity(
            currentTokens = currentTokens,
            messageCharacters = message.content.length,
            maxOutputTokens = record.config.settings.maxOutputTokens,
            contextLimit = record.config.contextLimit
        )
        if (!fits(record.estimatedContextTokens)) {
            // A new user turn may compact older history first, so check the compacted size before refusing the request.
            val compacted = compactedContextTokens(
                record.config.systemPrompt.length,
                record.history.toList(),
                record.config.settings.retainedHistoryMessages,
                record.pinnedTurns
            )
            if (message.role != InferenceProtocol.ROLE_USER || !fits(compacted)) {
                throw RuntimeSessionException("CONTEXT_EXHAUSTED", "Close this session and open a new one; its context window is full")
            }
            record.compactBeforeNextRequest = true
        }
        record.activeRequestId = message.requestId
        record.state = InferenceProtocol.SESSION_GENERATING
    }

    /** Keeps the pinned turns and the newest retained turns. Call only while holding [engineMutex]. */
    private fun compact(record: SessionRecord) = synchronized(sessionLock) {
        record.compactBeforeNextRequest = false
        val retained = compactedRuntimeHistory(record.history.toList(), record.config.settings.retainedHistoryMessages, record.pinnedTurns)
        record.history.clear()
        retained.forEach(record.history::addLast)
        record.historyRevision++
        record.estimatedContextTokens = estimatedTokenCount(record.config.systemPrompt.length + retained.sumOf { it.characters })
        log("Retained session context compacted without changing its session ID")
    }

    /**
     * The history turn for a client message. A tool result that answers a tool call in this chat
     * becomes a native tool turn; any other tool result keeps the older text envelope.
     */
    private fun historyTurn(record: SessionRecord, message: RuntimeSessionMessage): RuntimeHistoryMessage {
        if (message.role != InferenceProtocol.ROLE_TOOL) return RuntimeHistoryMessage(message.role, modelContentFor(message.role, message.content, message.toolCallId))
        val call = record.history.reversed().asSequence().flatMap { it.toolCalls.asSequence() }.firstOrNull { it.id == message.toolCallId }
            ?: return RuntimeHistoryMessage(ROLE_TOOL_TURN, modelContentFor(message.role, message.content, message.toolCallId))
        return RuntimeHistoryMessage(ROLE_TOOL_TURN, message.content, toolCallId = call.id, toolName = call.name)
    }

    private fun completeRequest(record: SessionRecord, message: RuntimeSessionMessage, turn: RuntimeHistoryMessage, reply: EngineReply) = synchronized(sessionLock) {
        record.messageCount += 2
        record.history.addLast(turn)
        record.history.addLast(RuntimeHistoryMessage(RUNTIME_HISTORY_MODEL_ROLE, reply.text.trim(), reply.toolCalls))
        record.estimatedContextTokens = when {
            // Both engines report the whole prompt, cached part included.
            reply.promptTokens != null -> reply.promptTokens + (reply.outputTokens ?: 0)
            else -> record.estimatedContextTokens + estimatedTokenCount(turn.characters + reply.text.length)
        }
        if (record.history.size > MAX_HISTORY_TURNS) {
            val retained = compactedRuntimeHistory(record.history.toList(), MAX_HISTORY_TURNS / 2, record.pinnedTurns)
            record.history.clear()
            retained.forEach(record.history::addLast)
            record.historyRevision++
        }
        record.activeRequestId = null
        record.state = InferenceProtocol.SESSION_OPEN
        record.completedRequestIds.addLast(message.requestId)
        while (record.completedRequestIds.size > MAX_REMEMBERED_REQUEST_IDS) record.completedRequestIds.removeFirst()
    }

    private fun abandonRequest(key: RuntimeSessionKey, requestId: String, restartRequired: Boolean) = synchronized(sessionLock) {
        sessions[key]?.takeIf { it.activeRequestId == requestId }?.let { record ->
            record.activeRequestId = null
            // The turn was not added to the history, so the native state no longer matches it.
            record.historyRevision++
            record.state = if (restartRequired) InferenceProtocol.SESSION_RESTART_REQUIRED else InferenceProtocol.SESSION_OPEN
        }
    }

    private fun invalidateEverySession() = synchronized(sessionLock) {
        sessions.values.forEach { record ->
            record.activeRequestId = null
            record.historyRevision++
            record.state = InferenceProtocol.SESSION_RESTART_REQUIRED
        }
    }

    private fun validateAttachments(model: InstalledModel, enabled: Set<ModelCapability>, attachments: List<ChatAttachment>) {
        attachments.forEach { attachment ->
            if (attachment.capability !in model.capabilities) {
                throw RuntimeSessionException("UNSUPPORTED_CAPABILITY", "${model.name} does not support ${attachment.capability.name.lowercase()} input")
            }
            if (attachment.capability !in enabled) {
                throw RuntimeSessionException("UNSUPPORTED_CAPABILITY", "This session did not enable ${attachment.capability.name.lowercase()} input")
            }
            if (!File(attachment.path).isFile) throw RuntimeSessionException("ATTACHMENT_UNAVAILABLE", "An attached file is no longer available")
        }
    }

    private fun SessionRecord.snapshot(created: Boolean = false) = RuntimeSessionStatus(
        sessionId = config.key.sessionId,
        clientName = config.clientName,
        state = state,
        messageCount = messageCount,
        estimatedContextTokens = estimatedContextTokens,
        activeRequestId = activeRequestId,
        created = created
    )

    private fun events(model: InstalledModel) = object : EngineEvents {
        override fun log(message: String) = this@RuntimeEngine.log(message)
        override fun loaded(backend: String, milliseconds: Long, note: String) {
            _metrics.value = _metrics.value.copy(backend = backend, activeModel = model.name, loadedModelId = model.id, loadMilliseconds = milliseconds)
                .logged("${model.name} loaded on $backend${if (note.isNotBlank()) " $note" else ""}")
        }
    }

    private fun log(message: String) {
        _metrics.value = _metrics.value.logged(message)
    }

    private fun update(phase: RuntimePhase, task: String, model: String) {
        _metrics.value = _metrics.value.copy(phase = phase, currentTask = task, activeModel = model).logged(task)
    }

    private fun updateProgress(generatedCharacters: Int, started: Long) {
        _metrics.value = _metrics.value.copy(
            generationMilliseconds = System.currentTimeMillis() - started,
            outputTokens = estimatedTokenCount(generatedCharacters)
        )
    }

    private fun RuntimeMetrics.logged(message: String): RuntimeMetrics {
        val stamp = LocalTime.now().format(DateTimeFormatter.ofPattern("HH:mm:ss"))
        return copy(log = (listOf("$stamp  $message") + log).take(30))
    }

    private fun releaseEngines() {
        engines.forEach { it.release() }
        _metrics.value = _metrics.value.copy(loadedModelId = null)
    }

    override fun close() {
        synchronized(sessionLock) { sessions.clear() }
        releaseEngines()
        _metrics.value = _metrics.value.copy(phase = RuntimePhase.IDLE, backend = "Not loaded", currentTask = "Stopped")
    }

    companion object {
        private const val METRICS_UPDATE_INTERVAL_MS = 250L
        private const val MAX_REMEMBERED_REQUEST_IDS = 64
        private const val MAX_HISTORY_TURNS = 400
    }
}

/**
 * The pinned leading turns plus the newest [keepMessages] turns. The kept tail never starts with a
 * model turn or a native tool result, so no tool result is separated from its call.
 */
internal fun compactedRuntimeHistory(history: List<RuntimeHistoryMessage>, keepMessages: Int = 2, pinnedTurns: Int = 0): List<RuntimeHistoryMessage> {
    val pinned = history.take(pinnedTurns.coerceIn(0, history.size))
    val tail = history.drop(pinned.size).takeLast(keepMessages.coerceAtLeast(0))
        .dropWhile { it.role == RUNTIME_HISTORY_MODEL_ROLE || it.isNativeToolResult }
    return pinned + tail
}

/**
 * Remembers a GPU or NPU attempt across process death. If the runtime starts, finds an attempt that never
 * finished and Android says the process crashed, that backend crashed it and AUTO stops using it. A process
 * that Android closed for memory, an update or a force stop says nothing about the backend.
 */
internal open class BackendCrashGuard(private val context: Context, private val kind: String) {
    private val prefs = context.getSharedPreferences("runtime_${kind}_guard", Context.MODE_PRIVATE)
    private val pending = "${kind}_attempt_pending"
    private val unsafe = "${kind}_crashed_this_phone"

    /** True when this backend is known to crash this phone. A pending mark from a crashed run becomes permanent here. */
    fun consumeCrashMark(): Boolean {
        if (prefs.getBoolean(pending, false) && kind !in attemptsInThisProcess) {
            prefs.edit().apply { if (lastExitWasCrash()) putBoolean(unsafe, true) }.putBoolean(pending, false).commit()
        }
        return prefs.getBoolean(unsafe, false)
    }

    fun markAttempt() {
        attemptsInThisProcess += kind
        prefs.edit().putBoolean(pending, true).commit()
    }

    fun clearAttempt() {
        if (prefs.getBoolean(pending, false)) prefs.edit().putBoolean(pending, false).commit()
    }

    /** Lets the user try the backend again from Settings after a driver update. */
    fun reset() = prefs.edit().clear().commit()

    fun knownUnsafe() = prefs.getBoolean(unsafe, false)

    /** Before Android 11 the reason is not known, so an unfinished attempt counts as a crash. */
    private fun lastExitWasCrash(): Boolean {
        if (Build.VERSION.SDK_INT < 30) return true
        val exit = runCatching {
            context.getSystemService(ActivityManager::class.java).getHistoricalProcessExitReasons(null, 0, 1).firstOrNull()
        }.getOrNull() ?: return true
        return exitBlamesBackend(exit.reason, exit.status, exit.description)
    }

    private companion object {
        val attemptsInThisProcess: MutableSet<String> = java.util.Collections.synchronizedSet(mutableSetOf())
    }
}

/**
 * Whether the way a process ended points at the GPU or NPU it was using: a crash, a fatal signal other than
 * Android's own kill, or a phone maker's limit on the buffers those engines use ("used too many dmabuf resource").
 */
internal fun exitBlamesBackend(reason: Int, status: Int, description: String?): Boolean = when (reason) {
    ApplicationExitInfo.REASON_CRASH, ApplicationExitInfo.REASON_CRASH_NATIVE, ApplicationExitInfo.REASON_ANR -> true
    ApplicationExitInfo.REASON_SIGNALED -> status != SIGKILL
    else -> description?.contains("dmabuf", ignoreCase = true) == true
}

private const val SIGKILL = 9

internal class GpuCrashGuard(context: Context) : BackendCrashGuard(context, "gpu")
internal class NpuCrashGuard(context: Context) : BackendCrashGuard(context, "npu")

/**
 * Whether a trim level means real memory pressure. UI_HIDDEN (20) only says Nimbus AI's screen closed, and
 * BACKGROUND (40) that the process joined the cached list; neither asks for memory, and unloading on them
 * dropped a model the person had just loaded as soon as they switched to another app.
 */
@Suppress("DEPRECATION")
internal fun trimReleasesEngine(level: Int): Boolean = when (level) {
    ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW, ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL -> true
    else -> level >= ComponentCallbacks2.TRIM_MEMORY_MODERATE
}

/** A request refusal for the phone's thermal state, or null when it may run. */
internal fun thermalRefusal(status: Int): RuntimeSessionException? =
    if (status >= PowerManager.THERMAL_STATUS_SEVERE) {
        RuntimeSessionException("TOO_HOT", "The phone is too hot to run the model. Retry when it has cooled down.")
    } else null

/** What one loaded engine must support. */
internal data class EngineProfile(
    val capabilities: Set<ModelCapability>,
    val contextTokens: Int,
    val maxImages: Int,
    val mtp: Boolean
)

/**
 * One engine serves every open session of a model. Its profile is the union of their
 * capabilities and the largest context and image count, so a new session widens the
 * engine instead of being refused. A loaded engine that already covers the request is kept.
 * MTP is engine-wide: while other sessions are open, the loaded value stays.
 */
internal fun sharedEngineProfile(requesting: EngineProfile, others: List<EngineProfile>, loaded: EngineProfile?): EngineProfile {
    val all = others + requesting
    val needed = EngineProfile(
        capabilities = all.flatMapTo(mutableSetOf()) { it.capabilities },
        contextTokens = all.maxOf { it.contextTokens },
        maxImages = all.maxOf { it.maxImages },
        mtp = if (others.isNotEmpty() && loaded != null) loaded.mtp else requesting.mtp
    )
    if (loaded != null && loaded.capabilities.containsAll(needed.capabilities) && loaded.contextTokens >= needed.contextTokens &&
        loaded.maxImages >= needed.maxImages && loaded.mtp == needed.mtp
    ) return loaded
    return needed
}

/** AUTO's backend order once a GPU crash on this phone is known. */
internal fun gpuAllowedOrder(order: List<RuntimeBackend>, gpuCrashed: Boolean): List<RuntimeBackend> =
    if (gpuCrashed) order.filter { it != RuntimeBackend.GPU }.ifEmpty { listOf(RuntimeBackend.CPU) } else order

/** The first idle session in opening order, or null when every session is busy. */
internal fun <K> oldestIdleSession(sessionsInOpeningOrder: List<Pair<K, Boolean>>): K? =
    sessionsInOpeningOrder.firstOrNull { (_, idle) -> idle }?.first

internal fun compactedContextTokens(systemPromptCharacters: Int, history: List<RuntimeHistoryMessage>, keepMessages: Int, pinnedTurns: Int = 0): Int =
    estimatedTokenCount(systemPromptCharacters + compactedRuntimeHistory(history, keepMessages, pinnedTurns).sumOf { it.characters })

internal fun sessionContextHasCapacity(
    currentTokens: Int,
    messageCharacters: Int,
    maxOutputTokens: Int,
    contextLimit: Int
): Boolean = currentTokens + estimatedTokenCount(messageCharacters) + maxOutputTokens <= contextLimit

internal fun modelContentFor(role: String, content: String, toolCallId: String?): String = when (role) {
    InferenceProtocol.ROLE_USER -> content
    InferenceProtocol.ROLE_TOOL -> {
        if (toolCallId.isNullOrBlank()) throw RuntimeSessionException("INVALID_MESSAGE", "toolCallId is required for a tool result")
        "<tool_result tool_call_id=\"$toolCallId\">\n$content\n</tool_result>"
    }
    else -> throw RuntimeSessionException("INVALID_ROLE", "Only user and tool messages are accepted")
}

class RuntimeCoordinator private constructor(context: Context) {
    val engine = RuntimeEngine(context.applicationContext)
    val embeddings = RuntimeEmbeddings(context.applicationContext)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    init {
        // Process-wide, so it works while no client is bound to the service.
        context.applicationContext.registerComponentCallbacks(object : ComponentCallbacks2 {
            @Suppress("DEPRECATION")
            override fun onTrimMemory(level: Int) {
                if (trimReleasesEngine(level)) scope.launch { embeddings.release(); engine.releaseEngineIfIdle("Android asked for memory") }
            }
            override fun onConfigurationChanged(newConfig: android.content.res.Configuration) = Unit
            @Deprecated("Deprecated in Java")
            override fun onLowMemory() { scope.launch { embeddings.release(); engine.releaseEngineIfIdle("Android reported low memory") } }
        })
    }

    companion object {
        @Volatile private var instance: RuntimeCoordinator? = null
        fun get(context: Context) = instance ?: synchronized(this) {
            instance ?: RuntimeCoordinator(context).also { instance = it }
        }
    }
}

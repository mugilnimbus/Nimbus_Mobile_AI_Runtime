package com.nimbus.ai.runtime

import android.content.ComponentCallbacks2
import android.content.Context
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.CoroutineScope
import android.os.PowerManager
import android.os.SystemClock
import com.google.ai.edge.litertlm.Backend
import com.google.ai.edge.litertlm.BenchmarkInfo
import com.google.ai.edge.litertlm.Content
import com.google.ai.edge.litertlm.Contents
import com.google.ai.edge.litertlm.Conversation
import com.google.ai.edge.litertlm.ConversationConfig
import com.google.ai.edge.litertlm.Engine
import com.google.ai.edge.litertlm.EngineConfig
import com.google.ai.edge.litertlm.ExperimentalApi
import com.google.ai.edge.litertlm.ExperimentalFlags
import com.google.ai.edge.litertlm.ResponseFormat
import com.google.ai.edge.litertlm.Message
import com.google.ai.edge.litertlm.SamplerConfig
import com.google.ai.edge.litertlm.ThinkingConfig
import com.nimbus.ai.contract.InferenceProtocol
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.Closeable
import java.io.File
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.util.ArrayDeque
import java.util.concurrent.atomic.AtomicInteger

@OptIn(ExperimentalApi::class)
class RuntimeEngine(private val context: Context) : Closeable {
    private data class SessionRecord(
        val config: RuntimeSessionConfig,
        var state: String = InferenceProtocol.SESSION_OPEN,
        var conversation: Conversation? = null,
        var activeRequestId: String? = null,
        var messageCount: Int = 0,
        var estimatedContextTokens: Int = estimatedTokenCount(config.systemPrompt.length),
        val history: ArrayDeque<RuntimeHistoryMessage> = ArrayDeque(),
        val completedRequestIds: ArrayDeque<String> = ArrayDeque(),
        /** Set when a user message fits only after the retained history is compacted. */
        var compactBeforeNextRequest: Boolean = false,
        /** True while this session's request runs on the NPU engine. */
        var onNpu: Boolean = false
    )

    private val engineMutex = Mutex()
    private val sessionLock = Any()
    private val sessions = linkedMapOf<RuntimeSessionKey, SessionRecord>()
    /** Sessions removed to make room; their conversations close at the next engine step. */
    private val evicted = mutableListOf<SessionRecord>()
    private var engine: Engine? = null
    private var loadedIdentity: String? = null
    private var loadedProfile: EngineProfile? = null
    private var loadedModelId: String? = null
    private val npu = NpuTextEngine(context)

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
        SessionRecord(config).also { sessions[config.key] = it }.snapshot(created = true)
    }

    /**
     * Gives a new session the earlier turns of a stateless chat request. Roles are "user" and "model".
     * Allowed only before the session's first message.
     */
    fun seedHistory(key: RuntimeSessionKey, turns: List<Pair<String, String>>) = synchronized(sessionLock) {
        val record = sessions[key] ?: throw RuntimeSessionException("SESSION_NOT_FOUND", "The inference session is not open")
        if (record.conversation != null || record.history.isNotEmpty()) throw RuntimeSessionException("SESSION_BUSY", "History can be set only before the first message")
        turns.forEach { (role, text) -> record.history.addLast(RuntimeHistoryMessage(role, text)) }
        record.estimatedContextTokens += estimatedTokenCount(turns.sumOf { it.second.length })
    }

    fun sessionStatus(key: RuntimeSessionKey): RuntimeSessionStatus = synchronized(sessionLock) {
        sessions[key]?.snapshot() ?: throw RuntimeSessionException("SESSION_NOT_FOUND", "The inference session is not open")
    }

    /** Open sessions per client name, for the Apps screen. */
    fun sessionsByClient(): Map<String, Int> = synchronized(sessionLock) { sessions.values.groupingBy { it.config.clientName }.eachCount() }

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
        val streamedText = BoundedStreamingText()
        var usedBackend = "Not loaded"
        try {
            return engineMutex.withLock {
                closeEvicted()
                val record = synchronized(sessionLock) {
                    sessions[key] ?: throw RuntimeSessionException("SESSION_NOT_FOUND", "The inference session was closed")
                }
                val store = RuntimeModelStore(context)
                val model = store.installed().firstOrNull { it.id == record.config.modelId }
                    ?: throw RuntimeSessionException("MODEL_NOT_READY", "The session model is no longer installed")
                validateAttachments(model, record.config.capabilities, message.attachments)
                update(RuntimePhase.LOADING, "Loading ${model.name}", model.name)
                val profile = synchronized(sessionLock) {
                    sharedEngineProfile(
                        requesting = record.profile(),
                        others = sessions.values.filter { it !== record && it.config.modelId == model.id }.map { it.profile() },
                        loaded = loadedProfile?.takeIf { loadedModelId == model.id }
                    )
                }
                runOnNpu(record, model, store, message, profile, started, streamedText, onDelta) { enteredModel = true }
                    ?.let { return@withLock it }
                val active = withContext(Dispatchers.Default) {
                    ensureEngine(store.fileFor(model), model, profile, record.config.settings)
                }
                usedBackend = _metrics.value.backend
                if (record.compactBeforeNextRequest || (record.conversation != null && shouldRotateNativeHistory(record, message))) {
                    record.compactBeforeNextRequest = false
                    val retained = compactedRuntimeHistory(
                        record.history.toList(),
                        record.config.settings.retainedHistoryMessages
                    )
                    runCatching { record.conversation?.close() }
                    record.conversation = createConversation(active, record, retained)
                    record.history.clear()
                    retained.forEach(record.history::addLast)
                    record.estimatedContextTokens = estimatedTokenCount(
                        record.config.systemPrompt.length + retained.sumOf { it.content.length }
                    )
                    _metrics.value = _metrics.value.logged("Retained session context compacted without changing its session ID")
                }
                val conversation = record.conversation ?: createConversation(active, record, record.history.toList())
                    .also { created -> synchronized(sessionLock) { record.conversation = created } }
                val parts = message.attachments.map { attachment ->
                    when (attachment.capability) {
                        ModelCapability.VISION -> Content.ImageFile(attachment.path)
                        ModelCapability.AUDIO -> Content.AudioFile(attachment.path)
                        ModelCapability.TEXT -> Content.Text(
                            File(attachment.path).readText().take(record.config.settings.maxTextAttachmentCharacters)
                        )
                        ModelCapability.EMBEDDING -> throw RuntimeSessionException("INVALID_ATTACHMENT", "Embedding is not an attachment type")
                    }
                } + Content.Text(message.modelContent())
                update(RuntimePhase.GENERATING, "Generating response", model.name)
                enteredModel = true
                var lastMetricsAt = 0L
                withContext(Dispatchers.Default) {
                    // With a reply schema, LiteRT-LM decodes only replies that match it.
                    val format = record.config.settings.responseSchema?.let { ResponseFormat.json(it) }
                    conversation.sendMessageAsync(Contents.of(parts), responseFormat = format).collect { response ->
                        val chunk = response.contents.contents.filterIsInstance<Content.Text>().joinToString("") { it.text }
                        if (chunk.isNotEmpty()) {
                            streamedText.append(chunk)
                            onDelta(chunk)
                            val now = SystemClock.elapsedRealtime()
                            if (now - lastMetricsAt >= METRICS_UPDATE_INTERVAL_MS) {
                                updateProgress(streamedText.value().length, started)
                                lastMetricsAt = now
                            }
                        }
                    }
                }
                val result = streamedText.value().trim()
                if (result.isBlank()) throw RuntimeSessionException("EMPTY_RESPONSE", "The model returned an empty response")
                val counted = runCatching { conversation.getBenchmarkInfo() }.getOrNull()?.takeIf { it.lastPrefillTokenCount > 0 }
                updateSafeMetrics(record, message, result.length, started, counted)
                completeRequest(record, message, result, counted?.let { it.lastPrefillTokenCount + it.lastDecodeTokenCount })
                if (usedBackend == "GPU") GpuCrashGuard(context).clearAttempt()
                scheduleIdleUnload(record.config.settings.idleUnloadMinutes)
                _metrics.value = _metrics.value.copy(
                    phase = RuntimePhase.READY,
                    currentTask = "Ready",
                    generationMilliseconds = System.currentTimeMillis() - started,
                    completedRequests = _metrics.value.completedRequests + 1,
                    lastError = null
                ).logged("Response completed for ${record.config.clientName}")
                RuntimeGenerationResult(
                    text = result,
                    backend = usedBackend,
                    modelId = model.id,
                    modelName = model.name,
                    promptTokens = _metrics.value.promptTokens,
                    outputTokens = _metrics.value.outputTokens,
                    estimatedContextTokens = record.estimatedContextTokens,
                    contextLimit = record.config.contextLimit,
                    generationMilliseconds = _metrics.value.generationMilliseconds
                )
            }
        } catch (cancelled: CancellationException) {
            abandonRequest(key, message.requestId, restartRequired = enteredModel)
            _metrics.value = _metrics.value.copy(phase = RuntimePhase.READY, currentTask = "Cancelled").logged("Request cancelled")
            throw cancelled
        } catch (memory: OutOfMemoryError) {
            abandonRequest(key, message.requestId, restartRequired = true)
            invalidateEverySession()
            closeEngineOnly()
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
            requestsInEngineOrQueue.decrementAndGet()
        }
    }

    fun cancelSessionRequest(key: RuntimeSessionKey, requestId: String): Boolean = synchronized(sessionLock) {
        val record = sessions[key]?.takeIf { it.activeRequestId == requestId } ?: return@synchronized false
        if (record.onNpu) { npu.stop(); return@synchronized true }
        record.conversation?.cancelProcess() != null
    }

    /**
     * Runs one text request on the NPU engine, or returns null so the LiteRT-LM engine runs it.
     * Call only while holding [engineMutex]. A failure before the first word also returns null.
     */
    private suspend fun runOnNpu(
        record: SessionRecord,
        model: InstalledModel,
        store: RuntimeModelStore,
        message: RuntimeSessionMessage,
        profile: EngineProfile,
        started: Long,
        streamedText: BoundedStreamingText,
        onDelta: (String) -> Unit,
        onEnteredModel: () -> Unit
    ): RuntimeGenerationResult? {
        val settings = record.config.settings
        val pack = store.npuPackFor(model)
        val grammar = settings.responseSchema?.let(JsonSchemaGrammar::toGbnf)
        val guard = NpuCrashGuard(context)
        val chosen = runsOnNpu(
            choice = settings.backend,
            packInstalled = pack != null,
            npuCrashed = guard.consumeCrashMark(),
            hasMedia = message.attachments.any { it.capability == ModelCapability.VISION || it.capability == ModelCapability.AUDIO },
            schemaExpressible = (settings.responseSchema == null || grammar != null) && !settings.thinkingEnabled
        )
        if (!chosen || pack == null) {
            if (npu.loaded) { npu.close(); _metrics.value = _metrics.value.logged("NPU engine released for a GPU request") }
            if (settings.backend == RuntimeBackend.NPU) _metrics.value = _metrics.value.logged("This request needs the GPU engine")
            return null
        }
        // One engine at a time keeps memory low: the NPU model and the LiteRT-LM model never load together.
        if (engine != null) {
            synchronized(sessionLock) { sessions.values.forEach { runCatching { it.conversation?.close() }; it.conversation = null } }
            closeLiteRtOnly()
        }
        val draft = store.companionFor(pack)
        if (draft != null && !draft.isFile) lifecycleScope.launch(Dispatchers.IO) { store.repairCompanion(pack) }
        guard.markAttempt()
        val loadStarted = System.currentTimeMillis()
        val loadedNow = runCatching { withContext(Dispatchers.IO) { npu.ensure(store.fileFor(pack), draft, profile.contextTokens) } }
            .getOrElse { failure ->
                guard.clearAttempt()
                npu.close()
                _metrics.value = _metrics.value.logged("NPU load failed; ${failure.message ?: "unsupported"}. Using the GPU engine")
                return null
            }
        if (loadedNow) {
            _metrics.value = _metrics.value.copy(loadMilliseconds = System.currentTimeMillis() - loadStarted)
                .logged("${model.name} loaded on NPU${if (draft?.isFile == true) " with MTP" else ""}")
        }
        _metrics.value = _metrics.value.copy(backend = "NPU", activeModel = model.name, phase = RuntimePhase.READY)
        if (record.compactBeforeNextRequest) {
            record.compactBeforeNextRequest = false
            val retained = compactedRuntimeHistory(record.history.toList(), settings.retainedHistoryMessages)
            record.history.clear()
            retained.forEach(record.history::addLast)
            record.estimatedContextTokens = estimatedTokenCount(record.config.systemPrompt.length + retained.sumOf { it.content.length })
            _metrics.value = _metrics.value.logged("Retained session context compacted without changing its session ID")
        }
        val attachedText = message.attachments.filter { it.capability == ModelCapability.TEXT }
            .joinToString("") { File(it.path).readText().take(settings.maxTextAttachmentCharacters) + "\n\n" }
        update(RuntimePhase.GENERATING, "Generating response", model.name)
        onEnteredModel()
        synchronized(sessionLock) { record.onNpu = true }
        var lastMetricsAt = 0L
        val stats = try {
            withContext(Dispatchers.IO) {
                npu.generate(record.config.systemPrompt, record.history.toList(), attachedText + message.modelContent(), settings, grammar) { chunk ->
                    streamedText.append(chunk)
                    onDelta(chunk)
                    val now = SystemClock.elapsedRealtime()
                    if (now - lastMetricsAt >= METRICS_UPDATE_INTERVAL_MS) {
                        updateProgress(streamedText.value().length, started)
                        lastMetricsAt = now
                    }
                }
            }
        } catch (cancelled: CancellationException) {
            npu.stop()
            throw cancelled
        } catch (failure: Throwable) {
            if (streamedText.value().isNotEmpty()) throw failure
            guard.clearAttempt()
            npu.close()
            _metrics.value = _metrics.value.logged("NPU answer failed; ${failure.message ?: "error"}. Using the GPU engine")
            return null
        } finally {
            synchronized(sessionLock) { record.onNpu = false }
        }
        guard.clearAttempt()
        val result = streamedText.value().trim()
        if (result.isBlank()) throw RuntimeSessionException("EMPTY_RESPONSE", "The model returned an empty response")
        completeRequest(record, message, result, null)
        synchronized(sessionLock) { record.estimatedContextTokens = stats.promptTokens + stats.reusedPromptTokens + stats.outputTokens }
        scheduleIdleUnload(settings.idleUnloadMinutes)
        val elapsed = System.currentTimeMillis() - started
        _metrics.value = _metrics.value.copy(
            phase = RuntimePhase.READY,
            currentTask = "Ready",
            backend = "NPU",
            generationMilliseconds = elapsed,
            promptTokens = stats.promptTokens + stats.reusedPromptTokens,
            outputTokens = stats.outputTokens,
            prefillTokensPerSecond = stats.prefillTokensPerSecond,
            decodeTokensPerSecond = stats.decodeTokensPerSecond,
            completedRequests = _metrics.value.completedRequests + 1,
            lastError = null
        ).logged("Response completed for ${record.config.clientName} on NPU (${stats.reusedPromptTokens} of ${stats.promptTokens + stats.reusedPromptTokens} prompt tokens reused)")
        return RuntimeGenerationResult(
            text = result,
            backend = "NPU",
            modelId = model.id,
            modelName = model.name,
            promptTokens = stats.promptTokens + stats.reusedPromptTokens,
            outputTokens = stats.outputTokens,
            estimatedContextTokens = record.estimatedContextTokens,
            contextLimit = record.config.contextLimit,
            generationMilliseconds = elapsed
        )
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
        record.conversation?.cancelProcess()
        engineMutex.withLock {
            closeEvicted()
            runCatching { record.conversation?.close() }
            record.conversation = null
            record.state = InferenceProtocol.SESSION_CLOSED
            if (!hasOpenSessions() && !RuntimeSettingsStore(context).load().keepWarm) closeEngineOnly()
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
     * Unloads the engine when no request runs. Sessions stay open and keep their history;
     * the next message reloads the engine and rebuilds its conversation.
     */
    suspend fun releaseEngineIfIdle(reason: String): Boolean {
        if (requestsInEngineOrQueue.get() > 0 || !engineMutex.tryLock()) return false
        try {
            if ((engine == null && !npu.loaded) || requestsInEngineOrQueue.get() > 0) return false
            closeEvicted()
            synchronized(sessionLock) {
                sessions.values.forEach { record -> runCatching { record.conversation?.close() }; record.conversation = null }
            }
            closeEngineOnly()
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
        records.forEach { record -> runCatching { record.conversation?.close() }; record.conversation = null }
    }

    /** Runtime model/profile changes are safe only when every client explicitly closed its session. */
    suspend fun releaseForReconfiguration(): Boolean = engineMutex.withLock {
        closeEvicted()
        if (hasOpenSessions()) return@withLock false
        closeEngineOnly()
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
            // A new user turn may compact older history first, so check the
            // compacted size before refusing the request.
            val compacted = compactedContextTokens(
                record.config.systemPrompt.length,
                record.history.toList(),
                record.config.settings.retainedHistoryMessages
            )
            if (message.role != InferenceProtocol.ROLE_USER || !fits(compacted)) {
                throw RuntimeSessionException("CONTEXT_EXHAUSTED", "Close this session and open a new one; its context window is full")
            }
            record.compactBeforeNextRequest = true
        }
        record.activeRequestId = message.requestId
        record.state = InferenceProtocol.SESSION_GENERATING
    }

    private fun completeRequest(record: SessionRecord, message: RuntimeSessionMessage, result: String, countedTokens: Int?) = synchronized(sessionLock) {
        record.messageCount += 2
        record.estimatedContextTokens += countedTokens ?: estimatedTokenCount(message.content.length + result.length)
        record.history.addLast(RuntimeHistoryMessage(message.role, message.modelContent()))
        record.history.addLast(RuntimeHistoryMessage(RUNTIME_HISTORY_MODEL_ROLE, result))
        while (record.history.size > record.config.settings.historyRotationMessages.coerceAtLeast(2) * 2) record.history.removeFirst()
        record.activeRequestId = null
        record.state = InferenceProtocol.SESSION_OPEN
        record.completedRequestIds.addLast(message.requestId)
        while (record.completedRequestIds.size > MAX_REMEMBERED_REQUEST_IDS) record.completedRequestIds.removeFirst()
    }

    private fun abandonRequest(key: RuntimeSessionKey, requestId: String, restartRequired: Boolean) = synchronized(sessionLock) {
        sessions[key]?.takeIf { it.activeRequestId == requestId }?.let { record ->
            record.activeRequestId = null
            if (restartRequired) {
                record.state = InferenceProtocol.SESSION_RESTART_REQUIRED
                runCatching { record.conversation?.close() }
                record.conversation = null
            } else {
                record.state = InferenceProtocol.SESSION_OPEN
            }
        }
    }

    private fun invalidateEverySession() = synchronized(sessionLock) {
        sessions.values.forEach { record ->
            record.activeRequestId = null
            record.state = InferenceProtocol.SESSION_RESTART_REQUIRED
            runCatching { record.conversation?.close() }
            record.conversation = null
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

    private fun RuntimeSessionMessage.modelContent(): String = modelContentFor(role, content, toolCallId)

    private fun shouldRotateNativeHistory(record: SessionRecord, message: RuntimeSessionMessage): Boolean {
        if (message.role != InferenceProtocol.ROLE_USER) return false
        val threshold = if (record.config.contextLimit <= 4_096) 4 else 12
        val configured = record.config.settings.historyRotationMessages
        return record.history.size >= if (record.config.contextLimit <= 4_096) minOf(4, configured) else configured
    }

    private fun createConversation(active: Engine, record: SessionRecord, history: List<RuntimeHistoryMessage>): Conversation =
        active.createConversation(
            ConversationConfig(
                systemInstruction = Contents.of(record.config.systemPrompt),
                initialMessages = history.map { item ->
                    when (item.role) {
                        RUNTIME_HISTORY_MODEL_ROLE -> Message.model(item.content)
                        // Protocol tool results already carry an explicit, escaped
                        // <tool_result> envelope. Preserve the same native role used
                        // during live generation when replaying bounded history.
                        else -> Message.user(item.content)
                    }
                },
                samplerConfig = SamplerConfig(
                    record.config.settings.topK,
                    record.config.settings.topP,
                    record.config.settings.temperature,
                    record.config.settings.seed
                ),
                prefillPrefaceOnInit = record.config.settings.prefillPrefaceOnInit,
                maxOutputToken = record.config.settings.maxOutputTokens,
                thinkingConfig = ThinkingConfig(
                    record.config.settings.thinkingEnabled,
                    record.config.settings.thinkingTokenBudget
                ),
                enableResponseFormat = record.config.settings.enableResponseFormat
            )
        )

    private fun SessionRecord.snapshot(created: Boolean = false) = RuntimeSessionStatus(
        sessionId = config.key.sessionId,
        clientName = config.clientName,
        state = state,
        messageCount = messageCount,
        estimatedContextTokens = estimatedContextTokens,
        activeRequestId = activeRequestId,
        created = created
    )

    /** Call only while holding [engineMutex]. Sessions keep their history across a reload. */
    private fun ensureEngine(file: File, model: InstalledModel, profile: EngineProfile, settings: RuntimeSettings): Engine {
        val enabled = profile.capabilities
        val identity = "${file.absolutePath}:${file.length()}:${file.lastModified()}:${settings.backend}:${settings.visionBackend}:${settings.audioBackend}:${profile.contextTokens}:${profile.maxImages}:${profile.mtp}:${enabled.sortedBy { it.name }}"
        engine?.takeIf { loadedIdentity == identity }?.let { return it }
        if (engine != null) {
            // Another session needs a larger profile: release native conversations, keep their history,
            // and rebuild each conversation on its next message.
            synchronized(sessionLock) {
                sessions.values.forEach { record -> runCatching { record.conversation?.close() }; record.conversation = null }
            }
            _metrics.value = _metrics.value.logged("Engine profile widened; open sessions keep their history")
        }
        closeLiteRtOnly()
        ExperimentalFlags.enableSpeculativeDecoding = profile.mtp && model.id.startsWith("gemma-4")
        // Exact per-turn prefill and decode token counts; replaces the characters / 4 estimate.
        ExperimentalFlags.enableBenchmark = true
        val cache = File(context.cacheDir, "litertlm").apply { mkdirs() }
        val loadStarted = System.currentTimeMillis()
        val gpu = GpuCrashGuard(context)
        val order = runtimeBackendOrder(settings.backend, enabled)
            .let { if (settings.backend.picksLiteRtBackend) gpuAllowedOrder(it, gpu.consumeCrashMark()) else it }
        val attempts = order.map { choice ->
            when (choice) {
                RuntimeBackend.GPU -> "GPU" to Backend.GPU()
                RuntimeBackend.CPU -> "CPU" to Backend.CPU()
                RuntimeBackend.AUTO, RuntimeBackend.NPU -> error("AUTO and NPU must be resolved before engine initialisation")
            }
        }
        var lastError: Throwable? = null
        for ((name, backend) in attempts) {
            // A GPU driver abort kills the process before Kotlin can catch it; the mark survives it.
            if (name == "GPU" && settings.backend.picksLiteRtBackend) gpu.markAttempt()
            val created = runCatching {
                Engine(
                    EngineConfig(
                        modelPath = file.absolutePath,
                        backend = backend,
                        visionBackend = if (ModelCapability.VISION in enabled) resolvedComponentBackend(settings.visionBackend, Backend.GPU()) else null,
                        audioBackend = if (ModelCapability.AUDIO in enabled) resolvedComponentBackend(settings.audioBackend, Backend.CPU()) else null,
                        maxNumTokens = profile.contextTokens,
                        maxNumImages = if (ModelCapability.VISION in enabled) profile.maxImages else null,
                        cacheDir = cache.absolutePath
                    )
                ).also(Engine::initialize)
            }
            if (created.isSuccess) {
                engine = created.getOrThrow()
                loadedIdentity = identity
                loadedProfile = profile
                loadedModelId = model.id
                _metrics.value = _metrics.value.copy(
                    backend = name,
                    activeModel = model.name,
                    loadMilliseconds = System.currentTimeMillis() - loadStarted,
                    phase = RuntimePhase.READY,
                    currentTask = "Ready"
                ).logged("${model.name} loaded on $name")
                return engine!!
            }
            lastError = created.exceptionOrNull()
            if (name == "GPU") gpu.clearAttempt()
            _metrics.value = _metrics.value.logged("$name load failed; ${lastError?.message ?: "unsupported"}")
            if (lastError is OutOfMemoryError) throw lastError
        }
        throw lastError ?: RuntimeSessionException("MODEL_LOAD_FAILED", "No supported backend could load this model")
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

    private fun updateSafeMetrics(record: SessionRecord, message: RuntimeSessionMessage, generatedCharacters: Int, started: Long, counted: BenchmarkInfo?) {
        val elapsed = (System.currentTimeMillis() - started).coerceAtLeast(1L)
        val outputTokens = counted?.lastDecodeTokenCount ?: estimatedTokenCount(generatedCharacters)
        _metrics.value = _metrics.value.copy(
            generationMilliseconds = elapsed,
            promptTokens = counted?.lastPrefillTokenCount ?: estimatedTokenCount(
                record.config.systemPrompt.length + record.history.sumOf { it.content.length } + message.content.length
            ),
            outputTokens = outputTokens,
            prefillTokensPerSecond = counted?.lastPrefillTokensPerSecond ?: 0.0,
            decodeTokensPerSecond = counted?.lastDecodeTokensPerSecond ?: (outputTokens * 1000.0 / elapsed)
        )
    }

    private fun RuntimeMetrics.logged(message: String): RuntimeMetrics {
        val stamp = LocalTime.now().format(DateTimeFormatter.ofPattern("HH:mm:ss"))
        return copy(log = (listOf("$stamp  $message") + log).take(30))
    }

    /** Closes both engines. */
    private fun closeEngineOnly() {
        npu.close()
        closeLiteRtOnly()
    }

    private fun closeLiteRtOnly() {
        engine?.close()
        engine = null
        loadedIdentity = null
        loadedProfile = null
        loadedModelId = null
    }

    override fun close() {
        synchronized(sessionLock) {
            sessions.values.forEach { runCatching { it.conversation?.close() } }
            sessions.clear()
        }
        closeEngineOnly()
        _metrics.value = _metrics.value.copy(phase = RuntimePhase.IDLE, backend = "Not loaded", currentTask = "Stopped")
    }

    companion object {
        private const val METRICS_UPDATE_INTERVAL_MS = 250L
        private const val MAX_REMEMBERED_REQUEST_IDS = 64
    }
}

/** AUTO and NPU let the runtime choose the LiteRT-LM backend, and skip a GPU known to crash. */
private val RuntimeBackend.picksLiteRtBackend get() = this == RuntimeBackend.AUTO || this == RuntimeBackend.NPU

private fun resolvedComponentBackend(choice: RuntimeBackend, automatic: Backend): Backend = when (choice) {
    RuntimeBackend.AUTO, RuntimeBackend.NPU -> automatic
    RuntimeBackend.GPU -> Backend.GPU()
    RuntimeBackend.CPU -> Backend.CPU()
}

internal data class RuntimeHistoryMessage(val role: String, val content: String)
internal const val RUNTIME_HISTORY_MODEL_ROLE = "model"

internal fun compactedRuntimeHistory(history: List<RuntimeHistoryMessage>, keepMessages: Int = 2): List<RuntimeHistoryMessage> =
    history.takeLast(keepMessages.coerceAtLeast(0))

/** Estimated context after compaction keeps only the newest retained messages. */
/**
 * Remembers a GPU or NPU attempt across process death. If the runtime starts and finds an
 * attempt that never finished, that backend crashed the process and AUTO stops using it.
 */
internal open class BackendCrashGuard(context: Context, private val kind: String) {
    private val prefs = context.getSharedPreferences("runtime_${kind}_guard", Context.MODE_PRIVATE)
    private val pending = "${kind}_attempt_pending"
    private val unsafe = "${kind}_crashed_this_phone"

    /** True when this backend is known to crash this phone. A pending mark from a crashed run becomes permanent here. */
    fun consumeCrashMark(): Boolean {
        if (prefs.getBoolean(pending, false) && kind !in attemptsInThisProcess) prefs.edit().putBoolean(unsafe, true).putBoolean(pending, false).commit()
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

    private companion object {
        val attemptsInThisProcess: MutableSet<String> = java.util.Collections.synchronizedSet(mutableSetOf())
    }
}

internal class GpuCrashGuard(context: Context) : BackendCrashGuard(context, "gpu")
internal class NpuCrashGuard(context: Context) : BackendCrashGuard(context, "npu")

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

internal fun compactedContextTokens(systemPromptCharacters: Int, history: List<RuntimeHistoryMessage>, keepMessages: Int): Int =
    estimatedTokenCount(systemPromptCharacters + compactedRuntimeHistory(history, keepMessages).sumOf { it.content.length })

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
                if (level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW) scope.launch { embeddings.release(); engine.releaseEngineIfIdle("Android asked for memory") }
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

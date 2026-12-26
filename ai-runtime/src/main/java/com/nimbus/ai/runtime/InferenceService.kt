package com.nimbus.ai.runtime

import android.app.Service
import android.content.Intent
import android.net.Uri
import android.os.Binder
import android.os.IBinder
import com.nimbus.ai.contract.IInferenceCallback
import com.nimbus.ai.contract.IInferenceService
import com.nimbus.ai.contract.InferenceProtocol
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

class InferenceService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private lateinit var runtimeEngine: RuntimeEngine
    private val requests = ConcurrentHashMap<RequestKey, Job>()
    /** One death watch per client app; Binder reports when that app's process dies. */
    private val watchedClients = ConcurrentHashMap<Int, IBinder>()

    private fun watchClient(ownerUid: Int, binder: IBinder) {
        if (watchedClients.putIfAbsent(ownerUid, binder) != null) return
        val linked = runCatching {
            binder.linkToDeath({
                watchedClients.remove(ownerUid)
                runtimeEngine.closeSessionsOwnedByLater(ownerUid)
            }, 0)
        }
        if (linked.isFailure) {
            watchedClients.remove(ownerUid)
            runtimeEngine.closeSessionsOwnedByLater(ownerUid)
        }
    }


    private data class RequestKey(val ownerUid: Int, val sessionId: String, val requestId: String)

    override fun onCreate() {
        super.onCreate()
        runtimeEngine = RuntimeCoordinator.get(applicationContext).engine
    }

    private val binder = object : IInferenceService.Stub() {
        override fun getStatusJson(): String {
            val store = RuntimeModelStore(applicationContext)
            val installed = store.installed()
            val model = runtimeEngine.servingModel(store, installed)
            return JSONObject(
                runtimeEngine.metrics.value.toJson(
                    version = BuildConfig.VERSION_NAME,
                    ready = model != null,
                    modelName = model?.name,
                    modelBytes = model?.bytes ?: 0L,
                    capabilities = model?.capabilities.orEmpty()
                )
            )
                .put(InferenceProtocol.FIELD_OPEN_SESSIONS, runtimeEngine.openSessionCount())
                .put("installedModels", JSONArray(installed.map { it.name }))
                .let { status -> servingStatus(applicationContext).let { serving -> serving.keys().forEach { status.put(it, serving.get(it)) }; status } }
                .toString()
        }

        override fun openSession(sessionConfigJson: String): String {
            val ownerUid = Binder.getCallingUid()
            return jsonResult {
                val input = parseProtocolObject(sessionConfigJson)
                runtimeEngine.openSession(buildSessionConfig(applicationContext, ownerUid, input)).toJson()
            }
        }

        override fun getSessionStatusJson(sessionId: String): String {
            val key = RuntimeSessionKey(Binder.getCallingUid(), sessionId)
            return jsonResult { runtimeEngine.sessionStatus(key).toJson() }
        }

        override fun sendMessage(sessionId: String, requestJson: String, callback: IInferenceCallback) {
            val ownerUid = Binder.getCallingUid()
            val key = RuntimeSessionKey(ownerUid, sessionId)
            watchClient(ownerUid, callback.asBinder())
            val request = runCatching { parseMessage(requestJson) }.getOrElse { error ->
                callback.safeEvent(errorEvent(sessionId, null, 0, error))
                return
            }
            val requestKey = RequestKey(ownerUid, sessionId, request.requestId)
            if (requests.containsKey(requestKey)) {
                callback.safeEvent(errorEvent(sessionId, request.requestId, 0, RuntimeSessionException("DUPLICATE_REQUEST", "That request is already running")))
                return
            }
            requests[requestKey] = scope.launch {
                InferenceWorkService.begin(applicationContext)
                val sequence = AtomicInteger(0)
                val imported = mutableListOf<File>()
                try {
                    val resolved = request.copy(attachments = importAttachments(request.attachments, imported))
                    callback.safeEvent(event(InferenceProtocol.EVENT_STARTED, sessionId, request.requestId, sequence.getAndIncrement()))
                    val timeout = RuntimeSettingsStore(applicationContext).load().requestTimeoutSeconds * 1_000L
                    val result = withTimeout(timeout) {
                        runtimeEngine.sendSessionMessage(key, resolved) { delta ->
                            callback.safeEvent(
                                event(InferenceProtocol.EVENT_DELTA, sessionId, request.requestId, sequence.getAndIncrement())
                                    .put(InferenceProtocol.FIELD_DELTA, delta)
                            )
                        }
                    }
                    callback.safeEvent(
                        event(InferenceProtocol.EVENT_COMPLETED, sessionId, request.requestId, sequence.getAndIncrement())
                            .put(InferenceProtocol.FIELD_TEXT, result.text)
                            .put(InferenceProtocol.FIELD_BACKEND, result.backend)
                            .put(InferenceProtocol.FIELD_MODEL_ID, result.modelId)
                            .put(InferenceProtocol.FIELD_MODEL_NAME, result.modelName)
                            .put(InferenceProtocol.FIELD_PROMPT_TOKENS, result.promptTokens)
                            .put(InferenceProtocol.FIELD_OUTPUT_TOKENS, result.outputTokens)
                            .put(InferenceProtocol.FIELD_TOTAL_TOKENS, result.promptTokens + result.outputTokens)
                            .put(InferenceProtocol.FIELD_ESTIMATED_CONTEXT_TOKENS, result.estimatedContextTokens)
                            .put(InferenceProtocol.FIELD_CONTEXT_LIMIT, result.contextLimit)
                            .put(InferenceProtocol.FIELD_GENERATION_MILLISECONDS, result.generationMilliseconds)
                            .put(InferenceProtocol.FIELD_FINISH_REASON, if (result.cutOff) InferenceProtocol.FINISH_LENGTH else InferenceProtocol.FINISH_STOP)
                    )
                } catch (_: TimeoutCancellationException) {
                    callback.safeEvent(
                        errorEvent(
                            sessionId,
                            request.requestId,
                            sequence.getAndIncrement(),
                            RuntimeSessionException("REQUEST_TIMEOUT", "Inference exceeded the configured request timeout")
                        )
                    )
                } catch (_: CancellationException) {
                    callback.safeEvent(
                        event(InferenceProtocol.EVENT_CANCELLED, sessionId, request.requestId, sequence.getAndIncrement())
                            .put(InferenceProtocol.FIELD_FINISH_REASON, InferenceProtocol.FINISH_CANCELLED)
                    )
                } catch (error: Throwable) {
                    callback.safeEvent(errorEvent(sessionId, request.requestId, sequence.getAndIncrement(), error))
                } finally {
                    imported.forEach { runCatching { it.delete() } }
                    requests.remove(requestKey)
                    InferenceWorkService.end(applicationContext)
                }
            }
        }

        override fun cancelSessionRequest(sessionId: String, requestId: String) {
            val ownerUid = Binder.getCallingUid()
            val key = RuntimeSessionKey(ownerUid, sessionId)
            requests.remove(RequestKey(ownerUid, sessionId, requestId))?.cancel()
            runtimeEngine.cancelSessionRequest(key, requestId)
        }

        override fun closeSession(sessionId: String): String {
            val ownerUid = Binder.getCallingUid()
            requests.entries.filter { it.key.ownerUid == ownerUid && it.key.sessionId == sessionId }.forEach { (key, job) ->
                requests.remove(key)
                job.cancel()
            }
            return jsonResult {
                runBlocking { runtimeEngine.closeSession(RuntimeSessionKey(ownerUid, sessionId)) }.toJson()
            }
        }
    }

    override fun onBind(intent: Intent?): IBinder {
        runtimeEngine.appsConnected(true)
        return binder
    }

    /** Android calls this when the last app disconnected or died. */
    override fun onUnbind(intent: Intent?): Boolean {
        runtimeEngine.appsConnected(false)
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        requests.values.forEach(Job::cancel)
        requests.clear()
        scope.cancel()
        super.onDestroy()
    }

    private fun parseMessage(raw: String): RuntimeSessionMessage {
        val input = parseProtocolObject(raw)
        val requestId = input.optString(InferenceProtocol.FIELD_REQUEST_ID)
        requireUuid(requestId, "requestId")
        val role = input.optString(InferenceProtocol.FIELD_ROLE)
        if (role != InferenceProtocol.ROLE_USER && role != InferenceProtocol.ROLE_TOOL) {
            throw RuntimeSessionException("INVALID_ROLE", "role must be user or tool")
        }
        val content = input.optString(InferenceProtocol.FIELD_CONTENT)
        if (content.isBlank() || content.length > MAX_MESSAGE_CHARACTERS) {
            throw RuntimeSessionException("INVALID_MESSAGE", "content is required and must be at most $MAX_MESSAGE_CHARACTERS characters")
        }
        val toolCallId = input.optString(InferenceProtocol.FIELD_TOOL_CALL_ID).takeIf { it.isNotBlank() }
        if (role == InferenceProtocol.ROLE_TOOL && toolCallId == null) {
            throw RuntimeSessionException("INVALID_MESSAGE", "toolCallId is required for a tool result")
        }
        val attachmentLimit = RuntimeSettingsStore(applicationContext).load().maxImages
        val attachments = input.optJSONArray(InferenceProtocol.FIELD_ATTACHMENTS)?.let { values ->
            if (values.length() > attachmentLimit) throw RuntimeSessionException("INVALID_ATTACHMENT", "At most $attachmentLimit attachments are accepted")
            (0 until values.length()).map { index ->
                val value = values.optJSONObject(index) ?: throw RuntimeSessionException("INVALID_ATTACHMENT", "Each attachment must be an object")
                val uri = value.optString(InferenceProtocol.FIELD_ATTACHMENT_URI)
                if (uri.isBlank()) throw RuntimeSessionException("INVALID_ATTACHMENT", "Attachment uri is required")
                val capability = runCatching {
                    ModelCapability.valueOf(value.optString(InferenceProtocol.FIELD_ATTACHMENT_CAPABILITY).uppercase())
                }.getOrElse { throw RuntimeSessionException("INVALID_ATTACHMENT", "Attachment capability must be TEXT, VISION, or AUDIO") }
                PendingAttachment(Uri.parse(uri), value.optString(InferenceProtocol.FIELD_ATTACHMENT_NAME).ifBlank { "Attachment ${index + 1}" }, capability)
            }
        }.orEmpty()
        return RuntimeSessionMessage(requestId, role, content, toolCallId, attachments.map(PendingAttachment::placeholder))
    }

    private fun importAttachments(placeholders: List<ChatAttachment>, imported: MutableList<File>): List<ChatAttachment> =
        placeholders.map { placeholder ->
            val uri = Uri.parse(placeholder.path)
            if (uri.scheme != "content") throw RuntimeSessionException("INVALID_ATTACHMENT", "Only content:// attachment URIs are accepted")
            val suffix = when (placeholder.capability) {
                ModelCapability.VISION -> ".image"
                ModelCapability.AUDIO -> ".audio"
                ModelCapability.TEXT -> ".txt"
                ModelCapability.EMBEDDING -> throw RuntimeSessionException("INVALID_ATTACHMENT", "Embedding is not an attachment type")
            }
            val directory = File(cacheDir, "service_attachments").apply { mkdirs() }
            val file = File.createTempFile("session-", suffix, directory)
            try {
                contentResolver.openInputStream(uri)?.use { input -> file.outputStream().use(input::copyTo) }
                    ?: throw RuntimeSessionException("ATTACHMENT_UNAVAILABLE", "The shared attachment could not be opened")
                val limitMb = RuntimeSettingsStore(applicationContext).load().maxAttachmentMegabytes
                if (file.length() > limitMb * 1024L * 1024L) {
                    throw RuntimeSessionException("ATTACHMENT_TOO_LARGE", "Attachments are limited to $limitMb MB")
                }
                imported += file
                ChatAttachment(file.absolutePath, placeholder.name, placeholder.capability)
            } catch (error: Throwable) {
                file.delete()
                throw error
            }
        }

    private data class PendingAttachment(val uri: Uri, val name: String, val capability: ModelCapability) {
        fun placeholder() = ChatAttachment(uri.toString(), name, capability)
    }

    private fun parseProtocolObject(raw: String): JSONObject {
        val input = runCatching { JSONObject(raw) }.getOrElse {
            throw RuntimeSessionException("INVALID_JSON", "Request must be a JSON object")
        }
        if (input.optInt(InferenceProtocol.FIELD_PROTOCOL_VERSION, -1) != InferenceProtocol.VERSION) {
            throw RuntimeSessionException("UNSUPPORTED_PROTOCOL", "Inference protocol ${InferenceProtocol.VERSION} is required")
        }
        return input
    }


    private fun RuntimeSessionStatus.toJson() = JSONObject()
        .put(InferenceProtocol.FIELD_PROTOCOL_VERSION, InferenceProtocol.VERSION)
        .put(InferenceProtocol.FIELD_SESSION_ID, sessionId)
        .put(InferenceProtocol.FIELD_CLIENT_NAME, clientName)
        .put(InferenceProtocol.FIELD_SESSION_STATE, state)
        .put(InferenceProtocol.FIELD_MESSAGE_COUNT, messageCount)
        .put(InferenceProtocol.FIELD_ESTIMATED_CONTEXT_TOKENS, estimatedContextTokens)
        .put(InferenceProtocol.FIELD_REQUEST_ID, activeRequestId ?: JSONObject.NULL)
        .put(InferenceProtocol.FIELD_CREATED, created)

    private fun event(type: String, sessionId: String, requestId: String?, sequence: Int) = JSONObject()
        .put(InferenceProtocol.FIELD_PROTOCOL_VERSION, InferenceProtocol.VERSION)
        .put(InferenceProtocol.FIELD_EVENT, type)
        .put(InferenceProtocol.FIELD_SESSION_ID, sessionId)
        .put(InferenceProtocol.FIELD_REQUEST_ID, requestId ?: JSONObject.NULL)
        .put(InferenceProtocol.FIELD_SEQUENCE, sequence)

    private fun errorEvent(sessionId: String, requestId: String?, sequence: Int, error: Throwable): JSONObject {
        val code = (error as? RuntimeSessionException)?.code ?: when (error) {
            is IllegalArgumentException -> "INVALID_REQUEST"
            else -> "INFERENCE_FAILED"
        }
        return event(InferenceProtocol.EVENT_ERROR, sessionId, requestId, sequence)
            .put(InferenceProtocol.FIELD_ERROR_CODE, code)
            .put(InferenceProtocol.FIELD_ERROR_MESSAGE, error.message?.take(240) ?: "Inference failed")
    }

    private fun jsonResult(block: () -> JSONObject): String = runCatching(block).getOrElse { error ->
        errorEvent("", null, 0, error)
    }.toString()

}

internal fun runtimeSettingsForSession(
    defaults: RuntimeSettings,
    contextLimit: Int,
    maxOutputTokens: Int,
    temperature: Double,
    topK: Int,
    topP: Double,
    seed: Int,
    systemPrompt: String
): RuntimeSettings = defaults.copy(
    contextTokens = contextLimit,
    maxOutputTokens = maxOutputTokens,
    temperature = temperature,
    topK = topK,
    topP = topP,
    seed = seed,
    systemPrompt = systemPrompt
)

internal fun boundedSessionContext(requested: Int, runtimeDefault: Int, modelMaximum: Int): Int =
    (if (requested > 0) requested else runtimeDefault).coerceIn(MIN_SESSION_CONTEXT_TOKENS, modelMaximum)

private const val MIN_SESSION_CONTEXT_TOKENS = 512

private fun IInferenceCallback.safeEvent(payload: JSONObject) = runCatching { onEvent(payload.toString()) }.let { Unit }

/** Validates a session request and builds its configuration. Shared by the Binder and HTTP endpoints. */
/**
 * Which model answers requests now, for any app: its id, name and capabilities, whether it is in
 * memory or loads on the next request, on which engine, and the context sizes. Apps cannot change it.
 */
internal fun servingStatus(context: android.content.Context): JSONObject {
    val engine = RuntimeCoordinator.get(context).engine
    val store = RuntimeModelStore(context)
    val model = engine.servingModel(store)
    val metrics = engine.metrics.value
    val loaded = model != null && metrics.loadedModelId == model.id
    return JSONObject()
        .put("available", model != null)
        .put("modelId", model?.id ?: JSONObject.NULL)
        .put("model", model?.name ?: JSONObject.NULL)
        .put("loaded", loaded)
        .put("backend", if (loaded) metrics.backend else "Not loaded")
        .put("isDefaultModel", model != null && model.id == store.active()?.id)
        .put("capabilities", JSONArray(model?.capabilities.orEmpty().map { it.name.lowercase() }))
        .put("contextTokens", RuntimeSettingsStore(context).load().contextTokens)
        .put("contextWindow", model?.contextWindow ?: 0)
}

internal fun buildSessionConfig(context: android.content.Context, ownerUid: Int, input: JSONObject): RuntimeSessionConfig {
    val sessionId = input.optString(InferenceProtocol.FIELD_SESSION_ID).ifBlank { UUID.randomUUID().toString() }
    requireUuid(sessionId, "sessionId")
    val clientName = input.optString(InferenceProtocol.FIELD_CLIENT_NAME).trim()
    if (clientName.isBlank() || clientName.length > 120) {
        throw RuntimeSessionException("INVALID_SESSION", "clientName is required and must be at most 120 characters")
    }
    val systemPrompt = input.optString(InferenceProtocol.FIELD_SYSTEM_PROMPT)
    if (systemPrompt.isBlank() || systemPrompt.length > MAX_SYSTEM_PROMPT_CHARACTERS) {
        throw RuntimeSessionException("INVALID_SESSION", "A non-empty per-session systemPrompt is required")
    }
    val defaults = RuntimeSettingsStore(context).load()
    val modelStore = RuntimeModelStore(context)
    // Apps never choose the model: a model id in the request is ignored, and the model loaded in
    // Nimbus AI, or the default model, answers. Status tells the app which one that is.
    val selectedModel = RuntimeCoordinator.get(context).engine.servingModel(modelStore)
        ?: throw RuntimeSessionException("MODEL_NOT_READY", "Choose a default model in Nimbus AI first")
    val requestedCapabilities = input.optJSONArray(InferenceProtocol.FIELD_CAPABILITIES)?.let { values ->
        buildSet {
            repeat(values.length()) { index ->
                val name = values.optString(index).trim().uppercase()
                val capability = runCatching { ModelCapability.valueOf(name) }.getOrElse {
                    throw RuntimeSessionException("INVALID_SESSION", "Unknown requested capability")
                }
                add(capability)
            }
        }
    }
    val capabilities = requestedCapabilities ?: selectedModel.capabilities
    if (capabilities.isEmpty() || ModelCapability.TEXT !in capabilities || !selectedModel.capabilities.containsAll(capabilities)) {
        throw RuntimeSessionException("UNSUPPORTED_CAPABILITY", "The requested model does not support this session capability profile")
    }
    val servingContext = defaults.contextTokens
    val contextLimit = boundedSessionContext(
        requested = input.optInt(InferenceProtocol.FIELD_CONTEXT_TOKENS, servingContext),
        runtimeDefault = servingContext,
        modelMaximum = minOf(selectedModel.contextWindow, servingContext)
    )
    val maxOutput = input.optInt(InferenceProtocol.FIELD_MAX_OUTPUT_TOKENS, defaults.maxOutputTokens)
        .coerceIn(MIN_OUTPUT_TOKENS, minOf(MAX_OUTPUT_TOKENS, contextLimit / 2))
    val settings = runtimeSettingsForSession(
        defaults = defaults,
        contextLimit = contextLimit,
        maxOutputTokens = maxOutput,
        temperature = input.optDouble(InferenceProtocol.FIELD_TEMPERATURE, defaults.temperature).coerceIn(0.0, 2.0),
        topK = input.optInt(InferenceProtocol.FIELD_TOP_K, defaults.topK).coerceIn(1, 128),
        topP = input.optDouble(InferenceProtocol.FIELD_TOP_P, defaults.topP).coerceIn(0.01, 1.0),
        seed = input.optInt(InferenceProtocol.FIELD_SEED, defaults.seed),
        systemPrompt = systemPrompt
    ).copy(
        enableMtp = input.optBoolean(InferenceProtocol.FIELD_ENABLE_MTP, defaults.enableMtp),
        enableResponseFormat = input.optBoolean(
            InferenceProtocol.FIELD_ENABLE_RESPONSE_FORMAT,
            defaults.enableResponseFormat
        ),
        // Thinking is set for this session only; other apps keep the runtime's own setting.
        thinkingEnabled = input.optBoolean(InferenceProtocol.FIELD_ENABLE_THINKING, defaults.thinkingEnabled),
        thinkingTokenBudget = input.optInt(InferenceProtocol.FIELD_THINKING_TOKENS, defaults.thinkingTokenBudget)
            .coerceIn(0, MAX_THINKING_TOKENS)
    ).let { settings ->
        val schema = responseSchema(input) ?: return@let settings
        settings.copy(enableResponseFormat = true, responseSchema = schema)
    }
    return RuntimeSessionConfig(
        key = RuntimeSessionKey(ownerUid, sessionId),
        clientName = clientName,
        capabilities = capabilities,
        systemPrompt = systemPrompt,
        contextLimit = contextLimit,
        settings = settings
    )
}

/** The session's reply schema: one JSON object, as text, of at most [MAX_RESPONSE_SCHEMA_CHARACTERS]. */
internal fun responseSchema(input: JSONObject): String? {
    val text = input.optString(InferenceProtocol.FIELD_RESPONSE_SCHEMA).takeIf { it.isNotBlank() } ?: return null
    if (text.length > MAX_RESPONSE_SCHEMA_CHARACTERS) {
        throw RuntimeSessionException("INVALID_SESSION", "The reply schema must be at most $MAX_RESPONSE_SCHEMA_CHARACTERS characters")
    }
    runCatching { JSONObject(text) }.getOrElse {
        throw RuntimeSessionException("INVALID_SESSION", "The reply schema must be one JSON object")
    }
    return text
}

internal fun requireUuid(value: String, field: String) {
    if (runCatching { UUID.fromString(value) }.isFailure) {
        throw RuntimeSessionException("INVALID_ID", "$field must be a UUID")
    }
}

internal const val MIN_CONTEXT_TOKENS = 512
internal const val MIN_OUTPUT_TOKENS = 32
internal const val MAX_OUTPUT_TOKENS = 8192
internal const val MAX_THINKING_TOKENS = 8192
internal const val MAX_RESPONSE_SCHEMA_CHARACTERS = 16_000
internal const val MAX_SYSTEM_PROMPT_CHARACTERS = 32_000
internal const val MAX_MESSAGE_CHARACTERS = 80_000

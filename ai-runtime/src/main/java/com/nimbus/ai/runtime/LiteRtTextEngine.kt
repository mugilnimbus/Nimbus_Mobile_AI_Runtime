package com.nimbus.ai.runtime

import android.content.Context
import com.google.ai.edge.litertlm.ActivationDataType
import com.google.ai.edge.litertlm.Backend
import com.google.ai.edge.litertlm.Content
import com.google.ai.edge.litertlm.Contents
import com.google.ai.edge.litertlm.Conversation
import com.google.ai.edge.litertlm.ConversationConfig
import com.google.ai.edge.litertlm.Engine
import com.google.ai.edge.litertlm.EngineConfig
import com.google.ai.edge.litertlm.ExperimentalApi
import com.google.ai.edge.litertlm.ExperimentalFlags
import com.google.ai.edge.litertlm.Message
import com.google.ai.edge.litertlm.OpenApiTool
import com.google.ai.edge.litertlm.ResponseFormat
import com.google.ai.edge.litertlm.SamplerConfig
import com.google.ai.edge.litertlm.ThinkingConfig
import com.google.ai.edge.litertlm.ToolCall
import com.google.ai.edge.litertlm.tool
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/**
 * Google LiteRT-LM on the GPU or CPU: text, images and audio. One engine serves every session;
 * each session keeps a native conversation, so a new turn reads only its own tokens.
 */
@OptIn(ExperimentalApi::class)
internal class LiteRtTextEngine(private val context: Context) : TextEngine {
    /** One session's native conversation; [tokens] is what it holds, so a reused chat reports its cached prompt. */
    private class NativeChat(val conversation: Conversation, val revision: Long, var turns: Int, var tokens: Int = 0)

    private var engine: Engine? = null
    private var identity: String? = null
    private var backendName = "GPU"
    private val chats = ConcurrentHashMap<RuntimeSessionKey, NativeChat>()

    /** The profile of the loaded engine, so the session layer can keep it when it already covers a request. */
    var loadedProfile: EngineProfile? = null
        private set
    var loadedModelId: String? = null
        private set

    override val label: String get() = backendName
    override val loaded: Boolean get() = engine != null

    override suspend fun generate(request: EngineRequest, events: EngineEvents, onDelta: (String) -> Unit): EngineReply {
        val active = ensureEngine(request, events)
        val chat = chats[request.session]?.takeIf { it.revision == request.historyRevision && it.turns == request.history.size }
            ?: run {
                chats.remove(request.session)?.let { runCatching { it.conversation.close() } }
                NativeChat(createConversation(active, request), request.historyRevision, request.history.size).also { chats[request.session] = it }
            }
        val message = when (request.turn.role) {
            ROLE_TOOL_TURN -> if (request.turn.isNativeToolResult) toolMessage(request.turn) else Message.user(request.turn.content)
            else -> Message.user(Contents.of(request.attachments.map { attachment ->
                when (attachment.capability) {
                    ModelCapability.VISION -> Content.ImageFile(attachment.path)
                    ModelCapability.AUDIO -> Content.AudioFile(attachment.path)
                    ModelCapability.TEXT -> Content.Text(File(attachment.path).readText().take(request.settings.maxTextAttachmentCharacters))
                    ModelCapability.EMBEDDING -> throw RuntimeSessionException("INVALID_ATTACHMENT", "Embedding is not an attachment type")
                }
            } + Content.Text(request.turn.content)))
        }
        val text = StringBuilder()
        val calls = mutableListOf<ToolCallItem>()
        // With a reply schema, LiteRT-LM decodes only replies that match it.
        val format = request.settings.responseSchema?.takeIf { request.tools.isEmpty() }?.let { ResponseFormat.json(it) }
        chat.conversation.sendMessageAsync(message, responseFormat = format).collect { response ->
            val chunk = response.contents.contents.filterIsInstance<Content.Text>().joinToString("") { it.text }
            if (chunk.isNotEmpty()) { text.append(chunk); onDelta(chunk) }
            response.toolCalls.forEach { call -> calls += ToolCallItem(newToolCallId(), call.name, writeJson(call.arguments)) }
        }
        chat.turns = request.history.size + 2
        val counted = runCatching { chat.conversation.getBenchmarkInfo() }.getOrNull()?.takeIf { it.lastPrefillTokenCount > 0 }
        // LiteRT-LM counts only this turn's new tokens; the rest of the prompt is already in the conversation.
        val reused = chat.tokens
        val prompt = counted?.let { reused + it.lastPrefillTokenCount }
        chat.tokens = if (prompt != null) prompt + counted.lastDecodeTokenCount else 0
        if (backendName == "GPU") GpuCrashGuard(context).clearAttempt()
        return EngineReply(
            text = text.toString(),
            toolCalls = calls,
            backend = backendName,
            promptTokens = prompt,
            reusedPromptTokens = if (prompt != null) reused else 0,
            outputTokens = counted?.lastDecodeTokenCount,
            prefillTokensPerSecond = counted?.lastPrefillTokensPerSecond ?: 0.0,
            decodeTokensPerSecond = counted?.lastDecodeTokensPerSecond ?: 0.0
        )
    }

    override fun cancel(session: RuntimeSessionKey) {
        chats[session]?.conversation?.cancelProcess()
    }

    override fun forget(session: RuntimeSessionKey) {
        chats.remove(session)?.let { runCatching { it.conversation.close() } }
    }

    /** Closes every native conversation; the engine stays loaded. */
    fun forgetAll() {
        chats.values.forEach { runCatching { it.conversation.close() } }
        chats.clear()
    }

    override suspend fun preload(request: EngineRequest, events: EngineEvents) {
        ensureEngine(request, events)
    }

    override fun release() {
        forgetAll()
        engine?.close()
        engine = null
        identity = null
        loadedProfile = null
        loadedModelId = null
    }

    private fun createConversation(active: Engine, request: EngineRequest): Conversation =
        active.createConversation(
            ConversationConfig(
                systemInstruction = Contents.of(request.systemPrompt),
                initialMessages = request.history.map(::nativeMessage),
                tools = request.tools.map { spec -> tool(OpenApiToolSpec(spec)) },
                // The client runs its own tools; the engine only returns the calls.
                automaticToolCalling = false,
                samplerConfig = SamplerConfig(request.settings.topK, request.settings.topP, request.settings.temperature, request.settings.seed),
                prefillPrefaceOnInit = request.settings.prefillPrefaceOnInit,
                maxOutputToken = request.settings.maxOutputTokens,
                thinkingConfig = ThinkingConfig(request.settings.thinkingEnabled, request.settings.thinkingTokenBudget),
                enableResponseFormat = request.settings.enableResponseFormat
            )
        )

    private fun nativeMessage(item: RuntimeHistoryMessage): Message = when {
        item.role == RUNTIME_HISTORY_MODEL_ROLE && item.toolCalls.isNotEmpty() -> Message.model(
            if (item.content.isBlank()) Contents.of(emptyList()) else Contents.of(item.content),
            item.toolCalls.map { ToolCall(it.name, jsonObjectMap(it.argumentsJson)) },
            emptyMap()
        )
        item.role == RUNTIME_HISTORY_MODEL_ROLE -> Message.model(item.content)
        item.isNativeToolResult -> toolMessage(item)
        // Older text-only tool results already carry a <tool_result> envelope.
        else -> Message.user(item.content)
    }

    private fun toolMessage(item: RuntimeHistoryMessage): Message =
        Message.tool(Contents.of(Content.ToolResponse(item.toolName!!, runCatching { MiniJson(item.content).parse() }.getOrNull() ?: item.content)))

    /** Call only while holding the engine lock. Sessions keep their history across a reload. */
    private fun ensureEngine(request: EngineRequest, events: EngineEvents): Engine {
        val file = request.modelFile
        val settings = request.settings
        val profile = request.profile
        val enabled = profile.capabilities
        val wanted = "${file.absolutePath}:${file.length()}:${file.lastModified()}:${settings.backend}:${settings.visionBackend}:${settings.audioBackend}:${profile.contextTokens}:${profile.maxImages}:${profile.mtp}:${enabled.sortedBy { it.name }}"
        engine?.takeIf { identity == wanted }?.let { return it }
        if (engine != null) events.log("Engine profile widened; open sessions keep their history")
        release()
        ExperimentalFlags.enableSpeculativeDecoding = profile.mtp && request.model.id.startsWith("gemma-4")
        // Exact per-turn prefill and decode token counts.
        ExperimentalFlags.enableBenchmark = true
        val cache = File(context.cacheDir, "litertlm").apply { mkdirs() }
        val loadStarted = System.currentTimeMillis()
        val gpu = GpuCrashGuard(context)
        val order = runtimeBackendOrder(settings.backend, enabled)
            .let { if (settings.backend.picksLiteRtBackend) gpuAllowedOrder(it, gpu.consumeCrashMark()) else it }
        var lastError: Throwable? = null
        for (choice in order) {
            val (name, backend) = when (choice) {
                RuntimeBackend.GPU -> "GPU" to Backend.GPU()
                RuntimeBackend.CPU -> "CPU" to Backend.CPU()
                RuntimeBackend.AUTO, RuntimeBackend.NPU -> error("AUTO and NPU must be resolved before engine initialisation")
            }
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
                        cacheDir = cache.absolutePath,
                        activationDataType = if (name == "GPU" && gpuNeedsFullPrecision(request.model.id)) ActivationDataType.FLOAT32 else null
                    )
                ).also(Engine::initialize)
            }
            if (created.isSuccess) {
                engine = created.getOrThrow()
                identity = wanted
                loadedProfile = profile
                loadedModelId = request.model.id
                backendName = name
                events.loaded(name, System.currentTimeMillis() - loadStarted)
                return engine!!
            }
            lastError = created.exceptionOrNull()
            if (name == "GPU") gpu.clearAttempt()
            events.log("$name load failed; ${lastError?.message ?: "unsupported"}")
            if (lastError is OutOfMemoryError) throw lastError
        }
        throw lastError ?: RuntimeSessionException("MODEL_LOAD_FAILED", "No supported backend could load this model")
    }
}

/** A client tool for LiteRT-LM. With automatic tool calling off, the engine never runs it. */
private class OpenApiToolSpec(private val spec: ToolSpec) : OpenApiTool {
    override fun getToolDescriptionJsonString(): String =
        "{\"name\":${writeJson(spec.name)},\"description\":${writeJson(spec.description)},\"parameters\":${spec.parametersJson}}"

    override fun execute(paramsJsonString: String): String =
        throw UnsupportedOperationException("The client runs ${spec.name}")
}

/** A JSON object's text as a map, for LiteRT-LM tool-call arguments. */
internal fun jsonObjectMap(json: String): Map<String, Any?> =
    @Suppress("UNCHECKED_CAST")
    (runCatching { MiniJson(json).parse() }.getOrNull() as? Map<String, Any?>) ?: emptyMap()

/** AUTO and NPU let the runtime choose the LiteRT-LM backend, and skip a GPU known to crash. */
internal val RuntimeBackend.picksLiteRtBackend get() = this == RuntimeBackend.AUTO || this == RuntimeBackend.NPU

private fun resolvedComponentBackend(choice: RuntimeBackend, automatic: Backend): Backend = when (choice) {
    RuntimeBackend.AUTO, RuntimeBackend.NPU -> automatic
    RuntimeBackend.GPU -> Backend.GPU()
    RuntimeBackend.CPU -> Backend.CPU()
}

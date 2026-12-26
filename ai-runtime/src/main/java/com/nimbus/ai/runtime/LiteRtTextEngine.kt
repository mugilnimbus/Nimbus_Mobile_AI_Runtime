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

/**
 * Google LiteRT-LM on the GPU or CPU: text, images and audio. One engine serves every session, and holds the
 * native conversation of the newest one, so its next turn reads only its own tokens. Another session's
 * conversation is built again from its history: LiteRT-LM needs 10 to 17 s to change between two open
 * conversations of Gemma 4 E4B, and reads a usual chat again in about 2 s.
 */
@OptIn(ExperimentalApi::class)
internal class LiteRtTextEngine(private val context: Context) : TextEngine {
    /** One session's native conversation; [tokens] is what it holds, so a reused chat reports its cached prompt. */
    private class NativeChat(val session: RuntimeSessionKey, val conversation: Conversation, val revision: Long, var turns: Int, var tokens: Int = 0)

    @Volatile private var engine: Engine? = null
    private var identity: String? = null
    private var backendName = "GPU"
    @Volatile private var live: NativeChat? = null

    /** The profile of the loaded engine, so the session layer can keep it when it already covers a request. */
    var loadedProfile: EngineProfile? = null
        private set
    var loadedModelId: String? = null
        private set

    override val label: String get() = backendName
    override val loaded: Boolean get() = engine != null

    override suspend fun generate(request: EngineRequest, events: EngineEvents, onDelta: (String) -> Unit): EngineReply {
        val active = ensureEngine(request, events)
        val chat = live?.takeIf { it.session == request.session && it.revision == request.historyRevision && it.turns == request.history.size }
            ?: run {
                closeChat()
                NativeChat(request.session, createConversation(active, request), request.historyRevision, request.history.size).also { live = it }
            }
        val message = when (request.turn.role) {
            ROLE_TOOL_TURN -> if (request.turn.isNativeToolResult) toolMessage(request.turn) else Message.user(plainMarks(request.turn.content))
            else -> Message.user(Contents.of(request.attachments.map { attachment ->
                when (attachment.capability) {
                    ModelCapability.VISION -> Content.ImageFile(attachment.path)
                    ModelCapability.AUDIO -> Content.AudioFile(attachment.path)
                    ModelCapability.TEXT -> Content.Text(File(attachment.path).readText().take(request.settings.maxTextAttachmentCharacters).let(::plainMarks))
                    ModelCapability.EMBEDDING -> throw RuntimeSessionException("INVALID_ATTACHMENT", "Embedding is not an attachment type")
                }
            } + Content.Text(plainMarks(request.turn.content))))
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
            cutOff = replyCutOff(counted?.lastDecodeTokenCount, request.settings.maxOutputTokens,
                chat.tokens.takeIf { it > 0 }, loadedProfile?.contextTokens ?: request.profile.contextTokens, calls.isNotEmpty()),
            prefillTokensPerSecond = counted?.lastPrefillTokensPerSecond ?: 0.0,
            decodeTokensPerSecond = counted?.lastDecodeTokensPerSecond ?: 0.0
        )
    }

    override fun cancel(session: RuntimeSessionKey) {
        live?.takeIf { it.session == session }?.conversation?.cancelProcess()
    }

    override fun forget(session: RuntimeSessionKey) {
        if (live?.session == session) closeChat()
    }

    /** Closes the native conversation; the engine stays loaded. */
    private fun closeChat() {
        live?.let { runCatching { it.conversation.close() } }
        live = null
    }

    override suspend fun preload(request: EngineRequest, events: EngineEvents) {
        ensureEngine(request, events)
    }

    override fun release() {
        closeChat()
        engine?.close()
        engine = null
        identity = null
        loadedProfile = null
        loadedModelId = null
    }

    private fun createConversation(active: Engine, request: EngineRequest): Conversation =
        active.createConversation(
            ConversationConfig(
                systemInstruction = Contents.of(plainMarks(request.systemPrompt)),
                initialMessages = request.history.map { nativeMessage(it, request) },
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

    private fun nativeMessage(item: RuntimeHistoryMessage, request: EngineRequest): Message = when {
        item.role == RUNTIME_HISTORY_MODEL_ROLE && item.toolCalls.isNotEmpty() -> Message.model(
            if (item.content.isBlank()) Contents.of(emptyList()) else Contents.of(plainMarks(item.content)),
            item.toolCalls.map { ToolCall(it.name, jsonObjectMap(plainJson(it.argumentsJson))) },
            emptyMap()
        )
        item.role == RUNTIME_HISTORY_MODEL_ROLE -> Message.model(plainMarks(item.content))
        item.isNativeToolResult -> toolMessage(item)
        // Older text-only tool results already carry a <tool_result> envelope.
        item.media.isEmpty() -> Message.user(plainMarks(item.content))
        else -> Message.user(Contents.of(item.media.map { nativeMedia(it, request) } + Content.Text(plainMarks(item.content))))
    }

    private fun nativeMedia(item: HistoryMedia, request: EngineRequest): Content {
        val bytes = item.bytes?.takeIf { item.capability == ModelCapability.TEXT || item.capability in request.model.capabilities }
            ?: return Content.Text(MISSING_MEDIA_NOTE)
        return when (item.capability) {
            ModelCapability.VISION -> Content.ImageBytes(bytes)
            ModelCapability.AUDIO -> Content.AudioBytes(bytes)
            else -> Content.Text(plainMarks(bytes.decodeToString()))
        }
    }

    private fun toolMessage(item: RuntimeHistoryMessage): Message =
        Message.tool(Contents.of(Content.ToolResponse(item.toolName!!, plainJson(item.content).let { text -> runCatching { MiniJson(text).parse() }.getOrNull() ?: text })))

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
            .let { if (settings.backend == RuntimeBackend.AUTO) gpuAllowedOrder(it, gpu.consumeCrashMark()) else it }
        var lastError: Throwable? = null
        for (choice in order) {
            val (name, backend) = when (choice) {
                RuntimeBackend.GPU -> "GPU" to Backend.GPU()
                RuntimeBackend.CPU -> "CPU" to Backend.CPU()
                RuntimeBackend.AUTO -> error("AUTO must be resolved before engine initialisation")
            }
            // A GPU driver abort kills the process before Kotlin can catch it; the mark survives it.
            if (name == "GPU" && settings.backend == RuntimeBackend.AUTO) gpu.markAttempt()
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
        "{\"name\":${writeJson(plainMarks(spec.name))},\"description\":${writeJson(plainMarks(spec.description))},\"parameters\":${plainJson(spec.parametersJson)}}"

    override fun execute(paramsJsonString: String): String =
        throw UnsupportedOperationException("The client runs ${spec.name}")
}

/** A JSON object's text as a map, for LiteRT-LM tool-call arguments. */
internal fun jsonObjectMap(json: String): Map<String, Any?> =
    @Suppress("UNCHECKED_CAST")
    (runCatching { MiniJson(json).parse() }.getOrNull() as? Map<String, Any?>) ?: emptyMap()

private fun resolvedComponentBackend(choice: RuntimeBackend, automatic: Backend): Backend = when (choice) {
    RuntimeBackend.AUTO -> automatic
    RuntimeBackend.GPU -> Backend.GPU()
    RuntimeBackend.CPU -> Backend.CPU()
}

private val controlMark = Regex("<\\|[^<>|\\s]{1,24}\\|?>|<[a-z_]{1,24}\\|>|<(?:bos|eos|pad|unk|mask)>")

/**
 * Client text with Gemma 4's control marks broken up by a zero-width space. LiteRT-LM reads a mark such as
 * `<|turn>` or `<|think|>` inside client text as the real control token, so a receipt or a web page could
 * open a false turn, switch reasoning on or make the request fail.
 */
internal fun plainMarks(text: String): String =
    if ('<' !in text) text else controlMark.replace(text) { "<\u200B${it.value.substring(1, it.value.length - 1)}\u200B>" }

/** [plainMarks] for JSON text. It works on the decoded strings, because `\\u003c` also decodes to `<`. */
internal fun plainJson(json: String): String {
    if ('<' !in json && "\\u" !in json) return json
    val value = runCatching { MiniJson(json).parse() }.getOrElse { return plainMarks(json) }
    return writeJson(plainValue(value))
}

private fun plainValue(value: Any?): Any? = when (value) {
    is String -> plainMarks(value)
    is Map<*, *> -> value.entries.associate { (key, item) -> plainMarks(key.toString()) to plainValue(item) }
    is List<*> -> value.map(::plainValue)
    else -> value
}

package com.nimbus.ai.runtime.server.engine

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
import com.nimbus.ai.api.NimbusErrorCode
import com.nimbus.ai.runtime.MiniJson
import com.nimbus.ai.runtime.ModelCapability
import com.nimbus.ai.runtime.RuntimeBackend
import com.nimbus.ai.runtime.gpuNeedsFullPrecision
import com.nimbus.ai.runtime.newToolCallId
import com.nimbus.ai.runtime.runtimeBackendOrder
import com.nimbus.ai.runtime.server.MediaKind
import com.nimbus.ai.runtime.server.ServerFailure
import com.nimbus.ai.runtime.server.ServerRequest
import com.nimbus.ai.runtime.server.ServerTool
import com.nimbus.ai.runtime.server.ServerToolCall
import com.nimbus.ai.runtime.server.ServerTurn
import com.nimbus.ai.runtime.server.conversation.LiveChat
import com.nimbus.ai.runtime.server.conversation.newestTurns
import com.nimbus.ai.runtime.server.control.chatCache
import com.nimbus.ai.runtime.writeJson
import java.util.Random

/**
 * Google LiteRT-LM on the GPU or CPU: text, images and audio. It holds one native conversation, because LiteRT-LM
 * needs 10 to 17 s to change between two open conversations of Gemma 4 E4B, and reads a usual chat again in about 2 s.
 */
@OptIn(ExperimentalApi::class)
internal class LiteRtTextEngine(private val context: Context) : TextEngine {
    /** [holds] is null until a complete answer ended, so nobody continues a chat in an unknown state. */
    private class NativeChat(val conversation: Conversation, var holds: LiveChat? = null)

    @Volatile private var engine: Engine? = null
    private var identity: String? = null
    private var backendName = "GPU"
    @Volatile private var live: NativeChat? = null

    override val loaded: Boolean get() = engine != null

    override suspend fun generate(request: EngineRequest, output: EngineOutput): EngineReply {
        val asked = request.conversation
        val known = live?.holds?.newTurns(asked)
        if (known == null) {
            forget()
            live = NativeChat(createConversation(checkNotNull(engine) { "No model is loaded" }, asked))
        }
        val chat = live!!
        val conversation = chat.conversation
        chat.holds = null
        val cached = if (known == null) 0 else conversation.getTokenCount()
        val text = StringBuilder()
        val calls = mutableListOf<ServerToolCall>()
        val limit = asked.maxOutputTokens + asked.reasoningTokens
        requireWanted(output)
        conversation.sendMessageAsync(
            message(known ?: newestTurns(asked.turns)),
            maxOutputToken = limit,
            thinkingConfig = ThinkingConfig(asked.reasoningTokens > 0, asked.reasoningTokens),
            // LiteRT-LM decodes only answers that match the schema.
            responseFormat = asked.responseSchema?.let { ResponseFormat.json(it) }
        ).collect { part ->
            if (!output.wanted) conversation.cancelProcess()
            requireWanted(output)
            part.channels.values.forEach { if (asked.reasoningTokens > 0 && it.isNotEmpty()) output.reasoning(it) }
            val chunk = part.contents.contents.filterIsInstance<Content.Text>().joinToString("") { it.text }
            if (chunk.isNotEmpty()) { text.append(chunk); output.text(chunk) }
            if (asked.responseSchema != null && endlessNumber(text)) {
                conversation.cancelProcess()
                throw ServerFailure(NimbusErrorCode.ENGINE_FAILED, "The model wrote a number without an end. Give response_schema more room")
            }
            part.toolCalls.forEach { call -> calls += ServerToolCall(newToolCallId(), call.name, writeJson(call.arguments)) }
        }
        val counted = runCatching { conversation.getBenchmarkInfo() }.getOrNull()?.takeIf { it.lastPrefillTokenCount > 0 }
        val used = runCatching { conversation.getTokenCount() }.getOrNull()?.takeIf { it > 0 }
        val cutOff = replyCutOff(counted?.lastDecodeTokenCount, limit, used, request.profile.contextTokens, calls.isNotEmpty())
        if (!cutOff) chat.holds = LiveChat.after(asked, ServerTurn.Assistant(text.toString(), calls))
        if (backendName == "GPU") GpuCrashGuard(context).clearAttempt()
        return EngineReply(
            text = text.toString(), toolCalls = calls, backend = backendName,
            // LiteRT-LM counts only the tokens that it read now.
            inputTokens = counted?.let { cached + it.lastPrefillTokenCount }, cachedInputTokens = counted?.let { cached },
            outputTokens = counted?.lastDecodeTokenCount, contextUsedTokens = used, cutOff = cutOff,
            readPerSecond = counted?.lastPrefillTokensPerSecond ?: 0.0, writtenPerSecond = counted?.lastDecodeTokensPerSecond ?: 0.0
        )
    }

    private fun requireWanted(output: EngineOutput) {
        if (!output.wanted) throw ServerFailure(NimbusErrorCode.INTERNAL, "The request already ended")
    }

    override fun cancel() {
        live?.conversation?.cancelProcess()
    }

    override fun forget() {
        live?.let { runCatching { it.conversation.close() } }
        live = null
    }

    override fun release() {
        forget()
        engine?.close()
        engine = null
        identity = null
    }

    private fun createConversation(active: Engine, asked: ServerRequest): Conversation = active.createConversation(
        ConversationConfig(
            systemInstruction = Contents.of(plainMarks(asked.instructions.orEmpty())),
            initialMessages = messages(asked.turns.dropLast(newestTurns(asked.turns).size)),
            tools = asked.tools.map { tool(OpenApiToolSpec(it)) },
            // The client runs its own tools; the engine only returns the calls.
            automaticToolCalling = false,
            samplerConfig = SamplerConfig(asked.topK, asked.topP, asked.temperature, asked.seed ?: Random().nextInt(Int.MAX_VALUE)),
            thinkingConfig = ThinkingConfig(asked.reasoningTokens > 0, asked.reasoningTokens),
            enableResponseFormat = asked.responseSchema != null
        )
    )

    /** One message for each turn, and one for all results of the same tool round. */
    private fun messages(turns: List<ServerTurn>): List<Message> {
        val messages = mutableListOf<Message>()
        var at = 0
        while (at < turns.size) {
            val results = turns.drop(at).takeWhile { it is ServerTurn.ToolResult }
            val together = results.ifEmpty { listOf(turns[at]) }
            messages += message(together)
            at += together.size
        }
        return messages
    }

    private fun message(turns: List<ServerTurn>): Message = when (val turn = turns.first()) {
        is ServerTurn.ToolResult -> Message.tool(Contents.of(turns.filterIsInstance<ServerTurn.ToolResult>().map { result ->
            Content.ToolResponse(result.toolName, plainJson(result.output).let { text -> runCatching { MiniJson(text).parse() }.getOrNull() ?: text })
        }))
        is ServerTurn.Assistant -> if (turn.calls.isEmpty()) Message.model(plainMarks(turn.text)) else Message.model(
            if (turn.text.isBlank()) Contents.of(emptyList()) else Contents.of(plainMarks(turn.text)),
            turn.calls.map { ToolCall(it.name, jsonObjectMap(plainJson(it.arguments))) },
            emptyMap()
        )
        is ServerTurn.User -> if (turn.media.isEmpty()) Message.user(plainMarks(turn.text)) else Message.user(Contents.of(
            turn.media.map { part ->
                val bytes = checkNotNull(part.data?.bytes) { "An attachment is gone" }
                if (part.kind == MediaKind.IMAGE) Content.ImageBytes(bytes) else Content.AudioBytes(bytes)
            } + listOfNotNull(turn.text.takeIf { it.isNotBlank() }?.let { Content.Text(plainMarks(it)) })
        ))
    }

    override suspend fun load(request: EngineRequest, events: EngineEvents) {
        val file = request.modelFile
        val profile = request.profile
        val wanted = "${file.absolutePath}:${file.length()}:${file.lastModified()}:$profile"
        if (engine != null && identity == wanted) return
        release()
        ExperimentalFlags.enableSpeculativeDecoding = profile.mtp && request.model.id.startsWith("gemma-4")
        // Exact token counts of each turn.
        ExperimentalFlags.enableBenchmark = true
        val cache = chatCache(context).apply { mkdirs() }
        val loadStarted = System.currentTimeMillis()
        val gpu = GpuCrashGuard(context)
        val automatic = profile.backend == RuntimeBackend.AUTO
        val order = runtimeBackendOrder(profile.backend, profile.capabilities).let { if (automatic) gpuAllowedOrder(it, gpu.consumeCrashMark()) else it }
        var lastError: Throwable? = null
        for (choice in order) {
            val onGpu = choice == RuntimeBackend.GPU
            // A GPU driver abort kills the process before Kotlin can catch it; the mark survives it.
            if (onGpu && automatic) gpu.markAttempt()
            val created = runCatching {
                Engine(
                    EngineConfig(
                        modelPath = file.absolutePath,
                        backend = if (onGpu) Backend.GPU() else Backend.CPU(),
                        // After a GPU crash, the pictures must not use the GPU either.
                        visionBackend = if (ModelCapability.VISION in profile.capabilities) (if (onGpu) Backend.GPU() else Backend.CPU()) else null,
                        audioBackend = if (ModelCapability.AUDIO in profile.capabilities) Backend.CPU() else null,
                        maxNumTokens = profile.contextTokens,
                        maxNumImages = if (ModelCapability.VISION in profile.capabilities) profile.maxImages else null,
                        cacheDir = cache.absolutePath,
                        activationDataType = if (onGpu && gpuNeedsFullPrecision(request.model.id)) ActivationDataType.FLOAT32 else null
                    )
                ).also(Engine::initialize)
            }
            if (created.isSuccess) {
                engine = created.getOrThrow()
                identity = wanted
                backendName = choice.name
                events.loaded(backendName, System.currentTimeMillis() - loadStarted)
                return
            }
            lastError = created.exceptionOrNull()
            if (onGpu) gpu.clearAttempt()
            events.log("${choice.name} load failed: ${lastError?.message ?: "unsupported"}")
            if (lastError is OutOfMemoryError) throw lastError
        }
        throw lastError ?: IllegalStateException("No supported backend could load this model")
    }
}

/** A client tool for LiteRT-LM. With automatic tool calling off, the engine never runs it. */
private class OpenApiToolSpec(private val spec: ServerTool) : OpenApiTool {
    override fun getToolDescriptionJsonString(): String =
        "{\"name\":${writeJson(plainMarks(spec.name))},\"description\":${writeJson(plainMarks(spec.description))},\"parameters\":${plainJson(spec.parametersJson)}}"

    override fun execute(paramsJsonString: String): String =
        throw UnsupportedOperationException("The client runs ${spec.name}")
}

/** A JSON object's text as a map, for LiteRT-LM tool-call arguments. */
internal fun jsonObjectMap(json: String): Map<String, Any?> =
    @Suppress("UNCHECKED_CAST")
    (runCatching { MiniJson(json).parse() }.getOrNull() as? Map<String, Any?>) ?: emptyMap()

/**
 * True if [answer] ends with more digits than any real number has. If a schema forbids what the model wants to write
 * next, another digit is often the only thing that it may write, and it goes on until the output limit.
 */
internal fun endlessNumber(answer: CharSequence): Boolean = answer.length >= MOST_DIGITS && (answer.length - MOST_DIGITS until answer.length).all { answer[it] in '0'..'9' }

private const val MOST_DIGITS = 32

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

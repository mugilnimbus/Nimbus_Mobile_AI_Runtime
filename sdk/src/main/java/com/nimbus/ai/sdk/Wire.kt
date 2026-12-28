package com.nimbus.ai.sdk

import com.nimbus.ai.api.NimbusErrorCode
import com.nimbus.ai.api.NimbusEventType
import org.json.JSONArray
import org.json.JSONObject
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Base64

/** The JSON of the contract, in both directions. */
internal object Wire {
    fun request(request: NimbusRequest): String = JSONObject().apply {
        request.instructions?.let { put("instructions", it) }
        var file = 0
        put("input", JSONArray(request.conversation.map { turn -> item(turn) { file++ } }))
        if (request.tools.isNotEmpty()) put("tools", JSONArray(request.tools.map { tool ->
            JSONObject().put("type", "function").put("name", tool.name).put("description", tool.description).put("parameters", JSONObject(tool.parametersJson))
        }))
        put("tool_choice", request.toolChoice.name.lowercase())
        request.responseSchema?.let { put("response_schema", JSONObject(it)) }
        put("max_output_tokens", request.maxOutputTokens)
        put("temperature", request.temperature)
        put("top_p", request.topP)
        put("top_k", request.topK)
        request.seed?.let { put("seed", it) }
        put("reasoning_tokens", request.reasoningTokens)
        request.conversationKey?.let { put("conversation_key", it) }
        put("priority", request.priority.name.lowercase())
        put("timeout_ms", request.timeoutMs)
    }.toString()

    /** The attachments of all inputs, in order, go with it. */
    fun embeddingRequest(inputs: List<EmbeddingInput>, dimensions: Int, priority: Priority, timeoutMs: Long): String {
        var file = 0
        return JSONObject().put("input", JSONArray(inputs.map { JSONObject().put("content", content("input_text", it.text, files(it.attachments) { file++ })) }))
            .put("dimensions", dimensions).put("priority", priority.name.lowercase()).put("timeout_ms", timeoutMs).toString()
    }

    fun vector(json: JSONObject): FloatArray {
        val numbers = ByteBuffer.wrap(Base64.getDecoder().decode(json.getString("vector"))).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer()
        return FloatArray(numbers.remaining()).also(numbers::get)
    }

    /** The attachments in the order in which [request] numbers them. */
    fun attachments(request: NimbusRequest): List<Attachment> = request.conversation.filterIsInstance<Turn.User>().flatMap { it.attachments }

    private fun item(turn: Turn, nextFile: () -> Int): JSONObject = when (turn) {
        is Turn.User -> message("user", "input_text", turn.text, files(turn.attachments, nextFile))
        is Turn.Assistant -> message("assistant", "output_text", turn.text)
        is Turn.ToolCall -> JSONObject().put("type", "function_call").put("call_id", turn.callId).put("name", turn.name).put("arguments", turn.arguments)
        is Turn.ToolResult -> JSONObject().put("type", "function_call_output").put("call_id", turn.callId).put("output", turn.output)
    }

    private fun message(role: String, type: String, text: String, files: List<JSONObject> = emptyList()) = JSONObject().put("type", "message").put("role", role)
        .put("content", content(type, text, files))

    private fun files(attachments: List<Attachment>, nextFile: () -> Int) = attachments.map { JSONObject().put("type", it.type).put("file", nextFile()) }
    private fun content(type: String, text: String, files: List<JSONObject>) = JSONArray(files + JSONObject().put("type", type).put("text", text))

    /** Null for an event type that this SDK does not know. */
    fun event(json: JSONObject): NimbusEvent? = when (json.optString("type")) {
        NimbusEventType.QUEUED -> NimbusEvent.Queued(json.optInt("position"))
        NimbusEventType.LOADING -> NimbusEvent.Loading(json.optString("modelName"))
        NimbusEventType.STARTED -> NimbusEvent.Started
        NimbusEventType.REASONING_DELTA -> NimbusEvent.ReasoningDelta(json.optString("text"))
        NimbusEventType.TEXT_DELTA -> NimbusEvent.TextDelta(json.optString("text"))
        NimbusEventType.TOOL_CALL -> NimbusEvent.ToolCall(json.optString("call_id"), json.optString("name"), json.optString("arguments"))
        NimbusEventType.COMPLETED -> NimbusEvent.Completed(
            when (json.optString("finishReason")) { "stop" -> FinishReason.STOP; "tool_calls" -> FinishReason.TOOL_CALLS; else -> FinishReason.LENGTH },
            usage(json.optJSONObject("usage") ?: JSONObject()), json.optString("modelId"), json.optString("backend")
        )
        NimbusEventType.FAILED -> NimbusEvent.Failed(error(json))
        NimbusEventType.CANCELLED -> NimbusEvent.Cancelled
        else -> null
    }

    fun error(json: JSONObject) = NimbusError(
        json.optString("code", NimbusErrorCode.INTERNAL), json.optString("message"), json.optBoolean("retryable"),
        json.count("retryAfterMs")?.toLong(), json.count("requiredTokens"), json.count("contextTokens")
    )

    private fun usage(json: JSONObject) = Usage(
        json.count("inputTokens"), json.count("cachedInputTokens"), json.count("outputTokens"), json.count("contextUsedTokens"), json.count("contextTokens"),
        json.optInt("leftOutTurns")
    )

    fun status(json: JSONObject): NimbusStatus {
        fun names(field: String) = (json.optJSONArray(field) ?: JSONArray()).let { list -> (0 until list.length()).map { list.optString(it) }.toSet() }
        return NimbusStatus(
            json.optString("appVersion"), json.optBoolean("ready"), json.optString("modelId").ifEmpty { null }, json.optString("modelName").ifEmpty { null },
            json.optBoolean("loaded"), names("inputs"), json.optInt("contextTokens"), json.optBoolean("embeddings"),
            permissions(names("granted"))
        )
    }

    private fun JSONObject.count(name: String): Int? = if (isNull(name)) null else optInt(name)

    val NimbusEvent.isFinal: Boolean
        get() = this is NimbusEvent.Completed || this is NimbusEvent.Failed || this is NimbusEvent.Cancelled
}

/** An error that the SDK itself reports. */
internal fun sdkError(code: String, message: String) = NimbusError(code, message, NimbusErrorCode.isRetryable(code))

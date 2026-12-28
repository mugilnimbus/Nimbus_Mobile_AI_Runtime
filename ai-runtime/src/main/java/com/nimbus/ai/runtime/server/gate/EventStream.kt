package com.nimbus.ai.runtime.server.gate

import com.nimbus.ai.api.NimbusApi
import com.nimbus.ai.api.NimbusEventType
import com.nimbus.ai.runtime.server.Answer
import com.nimbus.ai.runtime.server.ServerFailure
import org.json.JSONObject
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Base64

/**
 * The events of one request, in order and with exactly one ending.
 *
 * At most [NimbusApi.EVENT_WINDOW] events wait for an ack. After that, new text joins the text that already waits,
 * so a paused client costs memory for one answer and never fills Android's buffer of one-way calls.
 *
 * @param send gives one event to the client. It throws when the client is gone.
 * @param ended runs once, when the last event was sent or nobody can receive it any more.
 */
internal class EventStream(
    private val requestId: String,
    private val send: (String) -> Unit,
    private val ended: () -> Unit
) {
    private sealed interface Waiting
    private class Text(val type: String, val value: StringBuilder) : Waiting
    private class Event(val json: JSONObject) : Waiting

    private val lock = Any()
    private val waiting = ArrayDeque<Waiting>()
    private var sequence = 0
    private var acknowledged = 0
    private var finished = false
    private var closed = false

    /** The finish reason or the error code, or null if the app left before an ending. */
    @Volatile var ending: String? = null
        private set
    /** The answer, if the request got one. */
    @Volatile var answer: Answer? = null
        private set

    /** True after an ending was chosen, even if it still waits for the client. */
    val isFinished: Boolean get() = synchronized(lock) { finished }
    val isClosed: Boolean get() = synchronized(lock) { closed }

    fun queued(position: Int) = progress(event(NimbusEventType.QUEUED).put("position", position))
    fun loading(modelName: String) = progress(event(NimbusEventType.LOADING).put("modelName", modelName))
    fun started() = progress(event(NimbusEventType.STARTED))

    fun text(value: String) = written(NimbusEventType.TEXT_DELTA, value)
    fun reasoning(value: String) = written(NimbusEventType.REASONING_DELTA, value)

    private fun written(type: String, value: String) = change {
        if (finished || value.isEmpty()) return@change
        val last = waiting.lastOrNull()
        if (last is Text && last.type == type) last.value.append(value) else waiting.addLast(Text(type, StringBuilder(value)))
    }

    /** False if the call does not fit in one event. */
    fun toolCall(callId: String, name: String, arguments: String): Boolean {
        val json = event(NimbusEventType.TOOL_CALL).put("call_id", callId).put("name", name).put("arguments", arguments)
        if (json.toString().length > NimbusApi.MAX_EVENT_CHARACTERS - ENVELOPE_CHARACTERS) return false
        progress(json)
        return true
    }

    /** One vector, as little-endian float32 in Base64. */
    fun embedding(index: Int, vector: FloatArray) {
        val bytes = ByteBuffer.allocate(vector.size * Float.SIZE_BYTES).order(ByteOrder.LITTLE_ENDIAN).apply { asFloatBuffer().put(vector) }.array()
        progress(event(NimbusEventType.EMBEDDING).put("index", index).put("vector", Base64.getEncoder().encodeToString(bytes)))
    }

    fun embedded(modelId: String, dimensions: Int): Boolean =
        finish(event(NimbusEventType.COMPLETED).put("embeddingModelId", modelId).put("dimensions", dimensions), EMBEDDED)

    fun complete(answer: Answer): Boolean {
        val usage = JSONObject()
        answer.usage.inputTokens?.let { usage.put("inputTokens", it) }
        answer.usage.cachedInputTokens?.let { usage.put("cachedInputTokens", it) }
        answer.usage.outputTokens?.let { usage.put("outputTokens", it) }
        answer.usage.contextUsedTokens?.let { usage.put("contextUsedTokens", it) }
        usage.put("contextTokens", answer.usage.contextTokens).put("leftOutTurns", answer.usage.leftOutTurns)
        return finish(event(NimbusEventType.COMPLETED).put("finishReason", answer.finishReason).put("usage", usage)
            .put("modelId", answer.modelId).put("backend", answer.backend), answer.finishReason, answer)
    }

    fun fail(failure: ServerFailure): Boolean = finish(failed(failure), failure.code)
    fun cancelled(): Boolean = finish(event(NimbusEventType.CANCELLED), NimbusEventType.CANCELLED)

    /** The client has handled every event up to [upTo]. */
    fun ack(upTo: Int) = change { if (upTo in (acknowledged + 1)..sequence) acknowledged = upTo }

    /** The time limit passed. An unread rest of the answer is dropped, and the last event says so. */
    fun expire(failure: ServerFailure) = change {
        if (closed) return@change
        finished = true
        ending = failure.code
        waiting.clear()
        deliver(failed(failure))
        close()
    }

    /** The client died or cannot receive events. */
    fun abandon() = change { finished = true; close() }

    private fun failed(failure: ServerFailure) = event(NimbusEventType.FAILED).put("code", failure.code)
        .put("message", failure.message.orEmpty().take(MAX_MESSAGE_CHARACTERS)).put("retryable", failure.retryable).apply {
            failure.retryAfterMs?.let { put("retryAfterMs", it) }
            failure.requiredTokens?.let { put("requiredTokens", it) }
            failure.contextTokens?.let { put("contextTokens", it) }
        }

    private fun event(type: String) = JSONObject().put("type", type)

    private fun progress(json: JSONObject) = change { if (!finished) waiting.addLast(Event(json)) }

    private fun finish(json: JSONObject, reason: String, given: Answer? = null): Boolean {
        var chosen = false
        change {
            if (finished) return@change
            finished = true
            ending = reason
            answer = given
            chosen = true
            waiting.addLast(Event(json))
        }
        return chosen
    }

    private fun change(action: () -> Unit) {
        val endedNow = synchronized(lock) {
            val before = closed
            action()
            if (!closed) flush()
            closed && !before
        }
        if (endedNow) ended()
    }

    private fun flush() {
        while (!closed && waiting.isNotEmpty() && sequence - acknowledged < NimbusApi.EVENT_WINDOW) {
            when (val next = waiting.first()) {
                is Event -> { waiting.removeFirst(); deliver(next.json) }
                is Text -> {
                    val length = pieceLength(next.value)
                    val piece = next.value.substring(0, length)
                    if (length == next.value.length) waiting.removeFirst() else next.value.delete(0, length)
                    deliver(event(next.type).put("text", piece))
                }
            }
        }
        if (finished && waiting.isEmpty()) close()
    }

    /** A piece never ends between the two halves of one character, such as an emoji. */
    private fun pieceLength(text: CharSequence): Int = when {
        text.length <= MAX_TEXT_CHARACTERS -> text.length
        text[MAX_TEXT_CHARACTERS - 1].isHighSurrogate() -> MAX_TEXT_CHARACTERS - 1
        else -> MAX_TEXT_CHARACTERS
    }

    private fun deliver(json: JSONObject) {
        if (closed) return
        try {
            send(json.put("requestId", requestId).put("sequence", ++sequence).toString())
        } catch (_: Exception) {
            finished = true
            close()
        }
    }

    private fun close() {
        closed = true
        waiting.clear()
    }

    companion object {
        /** The ending of a request whose app left. No client ever gets it. */
        const val APP_LEFT = "app_left"
        /** The ending of a request that got all its vectors. */
        const val EMBEDDED = "embedded"
        /** 64 events of this size stay far below Android's shared 1 MB call buffer. */
        private const val MAX_TEXT_CHARACTERS = 2_000
        private const val MAX_MESSAGE_CHARACTERS = 500
        private const val ENVELOPE_CHARACTERS = 200
    }
}

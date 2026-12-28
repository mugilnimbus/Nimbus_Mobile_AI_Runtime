package com.nimbus.ai.runtime.server.requests

import com.nimbus.ai.api.NimbusApi
import com.nimbus.ai.api.NimbusErrorCode
import java.security.MessageDigest

/** An app, as Android reports it. The app itself never supplies any of this. */
internal data class Caller(val uid: Int, val packageName: String)

/** One conversation to answer, checked against the contract. It holds everything: the server keeps no chat. */
internal data class ServerRequest(
    val instructions: String?,
    val turns: List<ServerTurn>,
    val tools: List<ServerTool> = emptyList(),
    val responseSchema: String? = null,
    val maxOutputTokens: Int = 1_024,
    val temperature: Double = 0.7,
    val topP: Double = 0.95,
    val topK: Int = 40,
    val seed: Int? = null,
    val timeoutMs: Long = 240_000,
    val background: Boolean = false,
    /** Tokens for reasoning before the answer. 0 turns it off. */
    val reasoningTokens: Int = 0,
    /** The chat that this request continues, or null if the app gave no key. */
    val chat: ChatOwner? = null,
    /** For each turn, the position of its first item in the `input` of the client. */
    val inputItems: List<Int> = turns.indices.toList()
)

/** One chat of one app. Two apps with the same [key] have two chats. */
internal data class ChatOwner(val uid: Int, val key: String)

/** Inputs to turn into one vector each, checked against the contract. */
internal data class EmbeddingRequest(val inputs: List<ServerTurn.User>, val dimensions: Int, val timeoutMs: Long = 240_000, val background: Boolean = false)

internal sealed interface ServerTurn {
    data class User(val text: String, val media: List<Media> = emptyList()) : ServerTurn
    /** What the model said in one turn: text, tool calls, or both. */
    data class Assistant(val text: String, val calls: List<ServerToolCall> = emptyList()) : ServerTurn
    data class ToolResult(val callId: String, val toolName: String, val output: String) : ServerTurn
}

internal enum class MediaKind { IMAGE, AUDIO }

/** A picture or a sound of a turn. [file] is its position in the attachments of the call, and [data] comes from there. */
internal data class Media(val kind: MediaKind, val file: Int, val data: MediaData? = null)

/** Equal if the content is equal. A chat in memory keeps only the [digest]. */
internal class MediaData(val bytes: ByteArray?, private val digest: String) {
    constructor(bytes: ByteArray) : this(bytes, MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) })

    fun withoutBytes() = MediaData(null, digest)
    override fun equals(other: Any?) = other is MediaData && other.digest == digest
    override fun hashCode() = digest.hashCode()
}

internal data class ServerTool(val name: String, val description: String, val parametersJson: String)
internal data class ServerToolCall(val callId: String, val name: String, val arguments: String)

/** A refusal or failure with its code from the contract. */
internal class ServerFailure(
    val code: String,
    message: String,
    val retryAfterMs: Long? = null,
    val requiredTokens: Int? = null,
    val contextTokens: Int? = null
) : Exception(message) {
    val retryable: Boolean get() = NimbusErrorCode.isRetryable(code)
}

/** Exact counts from the engine. A count that the engine did not give is null, never an estimate. */
internal data class TokenUsage(
    val inputTokens: Int?,
    val cachedInputTokens: Int?,
    val outputTokens: Int?,
    val contextUsedTokens: Int?,
    val contextTokens: Int,
    /** The oldest items of the client's `input` that the model did not read. */
    val leftOutTurns: Int = 0
)

internal data class Answer(
    val finishReason: String,
    val usage: TokenUsage,
    val modelId: String,
    val backend: String,
    /** Tokens in one second. Only the screen shows them. */
    val readPerSecond: Double = 0.0,
    val writtenPerSecond: Double = 0.0
) {
    companion object {
        const val STOP = "stop"
        const val LENGTH = "length"
        const val TOOL_CALLS = "tool_calls"
    }
}

internal fun checkedTimeout(value: Long): Long {
    if (value !in NimbusApi.MIN_TIMEOUT_MS..NimbusApi.MAX_TIMEOUT_MS) {
        throw ServerFailure(NimbusErrorCode.INVALID_REQUEST, "timeout_ms must be ${NimbusApi.MIN_TIMEOUT_MS} to ${NimbusApi.MAX_TIMEOUT_MS}")
    }
    return value
}

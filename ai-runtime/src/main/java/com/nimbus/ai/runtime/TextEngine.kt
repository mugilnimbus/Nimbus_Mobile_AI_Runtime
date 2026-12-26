package com.nimbus.ai.runtime

import java.io.File

/**
 * One inference engine behind the runtime's API. The session layer ([RuntimeEngine]) owns
 * history, limits and routing; an adapter only turns a chat into a reply on its hardware.
 * A new engine is one new implementation of this interface. Call every method while holding
 * the runtime's engine lock, except [cancel].
 */
internal interface TextEngine {
    /** Short name for logs and metrics, such as "GPU". */
    val label: String
    /** True while the engine's model is in memory. */
    val loaded: Boolean

    /** Writes the reply to [request]'s newest turn. Streams visible text through [onDelta]. */
    suspend fun generate(request: EngineRequest, events: EngineEvents, onDelta: (String) -> Unit): EngineReply

    /** Stops the reply being written for [session]. Safe from any thread. */
    fun cancel(session: RuntimeSessionKey)

    /** Drops any native state the engine keeps for [session]. */
    fun forget(session: RuntimeSessionKey)

    /** Loads [request]'s model into memory without answering, for the Load button. */
    suspend fun preload(request: EngineRequest, events: EngineEvents)

    /** Unloads the model. Sessions keep their history in the session layer. */
    fun release()
}

/** A function the model may call, in OpenAI function-tool form. */
data class ToolSpec(val name: String, val description: String, val parametersJson: String)

/** A tool call the model wrote. [argumentsJson] is a JSON object. */
data class ToolCallItem(val id: String, val name: String, val argumentsJson: String)

/** Progress an adapter reports to the session layer. */
internal interface EngineEvents {
    fun log(message: String)
    fun loaded(backend: String, milliseconds: Long, note: String = "")
}

internal data class EngineRequest(
    val session: RuntimeSessionKey,
    val model: InstalledModel,
    val modelFile: File,
    val profile: EngineProfile,
    val settings: RuntimeSettings,
    val systemPrompt: String,
    val tools: List<ToolSpec>,
    /** The turns already in the chat, oldest first. */
    val history: List<RuntimeHistoryMessage>,
    /** Changes whenever the session layer rewrites [history] instead of appending to it. */
    val historyRevision: Long,
    /** The turn to answer. */
    val turn: RuntimeHistoryMessage,
    val attachments: List<ChatAttachment>
)

internal data class EngineReply(
    val text: String,
    val toolCalls: List<ToolCallItem>,
    val backend: String,
    /** Tokens the engine read for this turn. */
    val promptTokens: Int?,
    /** Tokens of the prompt the engine reused from its cache. */
    val reusedPromptTokens: Int = 0,
    val outputTokens: Int?,
    /** The reply stopped at a limit, so it is not complete. The engine library itself reports a normal end. */
    val cutOff: Boolean = false,
    val prefillTokensPerSecond: Double = 0.0,
    val decodeTokensPerSecond: Double = 0.0
)

/** One turn of a session's chat. Roles are "user", [RUNTIME_HISTORY_MODEL_ROLE] and "tool". */
internal data class RuntimeHistoryMessage(
    val role: String,
    val content: String,
    /** Tool calls in a model turn. */
    val toolCalls: List<ToolCallItem> = emptyList(),
    /** For a tool result: the call it answers. */
    val toolCallId: String? = null,
    /** For a tool result: the tool's name. Null for an older text-only tool result. */
    val toolName: String? = null,
    /** Pictures, audio and text files of a user turn, so a rebuilt chat still has them. */
    val media: List<HistoryMedia> = emptyList()
) {
    /** A tool result that answers a native tool call. */
    val isNativeToolResult: Boolean get() = role == ROLE_TOOL_TURN && toolName != null
    val characters: Int get() = content.length + toolCalls.sumOf { it.name.length + it.argumentsJson.length } + media.sumOf { it.characters }
}

/** An attachment that a chat keeps in memory, never on disk. [bytes] is null after the chat ran out of room for it. */
internal class HistoryMedia(val capability: ModelCapability, val bytes: ByteArray?) {
    /** The attachment's tokens, counted as text. Gemma 4 reads a picture as about 270 tokens. */
    val characters: Int get() = when {
        bytes == null -> MISSING_MEDIA_NOTE.length
        capability == ModelCapability.TEXT -> bytes.size
        else -> MEDIA_CHARACTERS
    }
}

/** Tells the model that an attachment is gone, so it does not guess. */
internal const val MISSING_MEDIA_NOTE = "[An attachment from earlier in this chat is no longer available.]"
private const val MEDIA_CHARACTERS = 1_100

/** Keeps the newest attachments of a chat, up to [maxBytes] and [maxPictures], and marks the others as gone. */
internal fun keepNewestMedia(history: List<RuntimeHistoryMessage>, maxBytes: Long, maxPictures: Int): List<RuntimeHistoryMessage> {
    var bytesLeft = maxBytes
    var picturesLeft = maxPictures
    return history.reversed().map { turn ->
        if (turn.media.none { it.bytes != null }) return@map turn
        turn.copy(media = turn.media.reversed().map { item ->
            val size = item.bytes?.size ?: return@map item
            val picture = item.capability == ModelCapability.VISION
            if (size > bytesLeft || (picture && picturesLeft == 0)) return@map HistoryMedia(item.capability, null)
            bytesLeft -= size
            if (picture) picturesLeft--
            item
        }.reversed())
    }.reversed()
}

internal const val RUNTIME_HISTORY_MODEL_ROLE = "model"
internal const val ROLE_TOOL_TURN = "tool"

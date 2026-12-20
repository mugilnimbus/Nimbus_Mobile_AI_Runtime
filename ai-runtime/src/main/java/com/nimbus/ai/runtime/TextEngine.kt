package com.nimbus.ai.runtime

import java.io.File

/**
 * One inference engine behind the runtime's API. The session layer ([RuntimeEngine]) owns
 * history, limits and routing; an adapter only turns a chat into a reply on its hardware.
 * A new engine is one new implementation of this interface. Call every method while holding
 * the runtime's engine lock, except [cancel].
 */
internal interface TextEngine {
    /** Short name for logs and metrics, such as "NPU". */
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
    val attachments: List<ChatAttachment>,
    /** A llama.cpp grammar for [RuntimeSettings.responseSchema], when it converts. */
    val grammar: String?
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
    val toolName: String? = null
) {
    /** A tool result that answers a native tool call. */
    val isNativeToolResult: Boolean get() = role == ROLE_TOOL_TURN && toolName != null
    val characters: Int get() = content.length + toolCalls.sumOf { it.name.length + it.argumentsJson.length }
}

internal const val RUNTIME_HISTORY_MODEL_ROLE = "model"
internal const val ROLE_TOOL_TURN = "tool"

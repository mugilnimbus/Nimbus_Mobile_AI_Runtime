package com.nimbus.ai.sdk

public sealed interface NimbusEvent {
    public data class Queued(val position: Int) : NimbusEvent
    public data class Loading(val modelName: String) : NimbusEvent
    public data object Started : NimbusEvent
    public data class ReasoningDelta(val text: String) : NimbusEvent
    public data class TextDelta(val text: String) : NimbusEvent
    public data class ToolCall(val callId: String, val name: String, val arguments: String) : NimbusEvent

    /** The answer is all [TextDelta] pieces together. */
    public data class Completed(val finishReason: FinishReason, val usage: Usage, val modelId: String, val backend: String) : NimbusEvent
    public data class Failed(val error: NimbusError) : NimbusEvent
    public data object Cancelled : NimbusEvent
}

public enum class FinishReason {
    STOP,
    /** The answer was cut off. Do not read it as complete. An unknown reason also becomes this one. */
    LENGTH,
    TOOL_CALLS
}

/** Exact counts from the engine. A count that it did not give is null, never an estimate. */
public data class Usage(
    val inputTokens: Int?,
    val cachedInputTokens: Int?,
    val outputTokens: Int?,
    /** Everything in the context after the answer. */
    val contextUsedTokens: Int?,
    /** The size of the context. */
    val contextTokens: Int?,
    /** The oldest turns of the conversation that the model did not read, because the chat was too long. 0 if it read all. */
    val leftOutTurns: Int = 0
)

/** [code] is one of the codes in the contract. The list can grow, so handle an unknown one by [retryable]. */
public data class NimbusError(
    val code: String,
    val message: String,
    val retryable: Boolean,
    val retryAfterMs: Long? = null,
    /** For `CONTEXT_EXCEEDED`: the exact length of what must fit. */
    val requiredTokens: Int? = null,
    val contextTokens: Int? = null
)

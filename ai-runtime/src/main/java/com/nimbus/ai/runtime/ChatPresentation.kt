package com.nimbus.ai.runtime

internal const val MAX_STREAMED_RESPONSE_CHARACTERS = 120_000

data class ModelResponsePresentation(
    val answer: String,
    val reasoning: String,
    val hasReasoning: Boolean,
    val reasoningComplete: Boolean
)

/**
 * Separates reasoning tags used by models such as Qwen from the answer shown in chat.
 * Incomplete reasoning is deliberately represented as progress instead of raw model text.
 */
fun presentModelResponse(raw: String): ModelResponsePresentation {
    val text = raw.trim()
    val open = text.indexOf("<think>", ignoreCase = true)
    if (open < 0) return ModelResponsePresentation(text, "", false, true)

    val openEnd = open + "<think>".length
    val close = text.indexOf("</think>", startIndex = openEnd, ignoreCase = true)
    val prefix = text.substring(0, open).trim()
    if (close < 0) {
        return ModelResponsePresentation(
            answer = prefix,
            reasoning = text.substring(openEnd).trim(),
            hasReasoning = true,
            reasoningComplete = false
        )
    }

    val suffix = text.substring(close + "</think>".length).trim()
    return ModelResponsePresentation(
        answer = listOf(prefix, suffix).filter(String::isNotBlank).joinToString("\n\n"),
        reasoning = text.substring(openEnd, close).trim(),
        hasReasoning = true,
        reasoningComplete = true
    )
}

fun finalChatMessage(raw: String): ChatMessageContent {
    val presentation = presentModelResponse(raw)
    val answer = presentation.answer.ifBlank {
        if (presentation.hasReasoning) {
            "The model reached its response limit before producing a final answer. Try a shorter question or increase Maximum response in Settings."
        } else {
            "The model returned no readable answer."
        }
    }
    return ChatMessageContent(answer, presentation.reasoning.takeIf(String::isNotBlank).orEmpty())
}

data class ChatMessageContent(val answer: String, val reasoning: String)

class BoundedStreamingText(private val maximumCharacters: Int = MAX_STREAMED_RESPONSE_CHARACTERS) {
    private val text = StringBuilder()

    init {
        require(maximumCharacters > 0)
    }

    fun append(chunk: String): String {
        if (chunk.isEmpty()) return text.toString()
        require(text.length + chunk.length <= maximumCharacters) {
            "The generated response exceeded the safe display limit. Reduce Maximum response in Settings."
        }
        text.append(chunk)
        return text.toString()
    }

    fun value(): String = text.toString()
}

fun modelListKey(section: String, id: String): String = "$section:$id"

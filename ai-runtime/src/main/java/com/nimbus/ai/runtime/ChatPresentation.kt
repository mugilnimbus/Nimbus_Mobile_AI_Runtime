package com.nimbus.ai.runtime

import com.nimbus.ai.runtime.models.ChatMessage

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
            "The model reached its response limit before producing a final answer. Try a shorter question."
        } else {
            "The model returned no readable answer."
        }
    }
    return ChatMessageContent(answer, presentation.reasoning.takeIf(String::isNotBlank).orEmpty())
}

/** The model's message for what it wrote, or none if it was stopped before its first word. */
internal fun writtenMessage(raw: String, reasoning: String = ""): List<ChatMessage> {
    if (raw.isBlank()) return emptyList()
    val content = finalChatMessage(raw)
    return listOf(ChatMessage(java.util.UUID.randomUUID().toString(), false, content.answer, reasoning.trim().ifEmpty { content.reasoning }, written = raw))
}

data class ChatMessageContent(val answer: String, val reasoning: String)

fun modelListKey(section: String, id: String): String = "$section:$id"

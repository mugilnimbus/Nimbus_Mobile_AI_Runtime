package com.nimbus.ai.runtime

import java.util.UUID

/**
 * Gemma 4's native tool-call text, as llama.cpp writes it:
 * `<|tool_call>call:add_expense{amount:4,note:<|"|>Coffee<|"|>}<tool_call|>`.
 * Keys are bare words, strings sit between `<|"|>` marks, and values nest like JSON.
 */
internal object Gemma4ToolCalls {
    const val START = "<|tool_call>"
    const val END = "<tool_call|>"
    private const val QUOTE = "<|\"|>"

    /** The text outside tool calls, and each call with its arguments as a JSON object. */
    fun parse(reply: String): Pair<String, List<ToolCallItem>> {
        val calls = mutableListOf<ToolCallItem>()
        val text = StringBuilder()
        var index = 0
        while (index < reply.length) {
            val start = reply.indexOf(START, index)
            if (start < 0) { text.append(reply, index, reply.length); break }
            text.append(reply, index, start)
            val end = reply.indexOf(END, start).let { if (it < 0) reply.length else it }
            parseCall(reply.substring(start + START.length, end))?.let(calls::add)
            index = if (end >= reply.length) reply.length else end + END.length
        }
        return text.toString().trim() to calls
    }

    private fun parseCall(body: String): ToolCallItem? {
        val call = body.trim().removePrefix("call:")
        val open = call.indexOf('{')
        if (open <= 0) return null
        val name = call.substring(0, open).trim()
        if (!name.matches(Regex("[A-Za-z0-9_.-]{1,64}"))) return null
        val value = runCatching { Reader(call, open).readValue() }.getOrNull() as? Map<*, *> ?: return null
        return ToolCallItem(newToolCallId(), name, writeJson(value))
    }

    private class Reader(private val text: String, var at: Int) {
        fun readValue(): Any? {
            skipSpace()
            return when {
                text.startsWith(QUOTE, at) -> {
                    val end = text.indexOf(QUOTE, at + QUOTE.length)
                    require(end >= 0) { "Unclosed string" }
                    text.substring(at + QUOTE.length, end).also { at = end + QUOTE.length }
                }
                text[at] == '"' -> {
                    val end = text.indexOf('"', at + 1)
                    require(end >= 0) { "Unclosed string" }
                    text.substring(at + 1, end).also { at = end + 1 }
                }
                text[at] == '{' -> readObject()
                text[at] == '[' -> readArray()
                else -> readWord()
            }
        }

        private fun readObject(): Map<String, Any?> {
            val result = LinkedHashMap<String, Any?>()
            at++
            skipSpace()
            if (text[at] == '}') { at++; return result }
            while (true) {
                skipSpace()
                val key = when {
                    text.startsWith(QUOTE, at) || text[at] == '"' -> readValue() as String
                    else -> {
                        val colon = text.indexOf(':', at)
                        require(colon > at) { "Missing key" }
                        text.substring(at, colon).trim().also { at = colon }
                    }
                }
                skipSpace()
                require(text[at] == ':') { "Missing colon" }
                at++
                result[key] = readValue()
                skipSpace()
                when (text[at]) {
                    ',' -> at++
                    '}' -> { at++; return result }
                    else -> error("Expected , or }")
                }
            }
        }

        private fun readArray(): List<Any?> {
            val result = mutableListOf<Any?>()
            at++
            skipSpace()
            if (text[at] == ']') { at++; return result }
            while (true) {
                result += readValue()
                skipSpace()
                when (text[at]) {
                    ',' -> at++
                    ']' -> { at++; return result }
                    else -> error("Expected , or ]")
                }
            }
        }

        private fun readWord(): Any? {
            val start = at
            while (at < text.length && text[at] !in ",}]") at++
            val word = text.substring(start, at).trim()
            return when (word) {
                "true" -> true
                "false" -> false
                "null" -> null
                else -> word.toLongOrNull() ?: word.toDoubleOrNull() ?: word
            }
        }

        private fun skipSpace() { while (at < text.length && text[at].isWhitespace()) at++ }
    }
}

/**
 * Passes streamed text through, and holds back everything from the first tool-call mark on,
 * so a client never sees tool-call markup as answer text.
 */
internal class ToolMarkupFilter(private val onText: (String) -> Unit) {
    private val pending = StringBuilder()
    private var inCall = false

    fun accept(chunk: String) {
        if (inCall) return
        pending.append(chunk)
        val start = pending.indexOf(Gemma4ToolCalls.START)
        if (start >= 0) {
            if (start > 0) onText(pending.substring(0, start))
            pending.clear()
            inCall = true
            return
        }
        // Keep a tail that could be the start of the mark.
        val keep = (1 until Gemma4ToolCalls.START.length).reversed()
            .firstOrNull { length -> pending.length >= length && Gemma4ToolCalls.START.startsWith(pending.substring(pending.length - length)) } ?: 0
        if (pending.length > keep) {
            onText(pending.substring(0, pending.length - keep))
            pending.delete(0, pending.length - keep)
        }
    }

    fun finish() {
        if (!inCall && pending.isNotEmpty()) onText(pending.toString())
        pending.clear()
    }
}

internal fun newToolCallId(): String = "call_" + UUID.randomUUID().toString().replace("-", "").take(20)

/** JSON text for maps, lists, strings, numbers, booleans and null, as [MiniJson] reads them. */
internal fun writeJson(value: Any?): String = StringBuilder().also { writeJson(value, it) }.toString()

private fun writeJson(value: Any?, out: StringBuilder) {
    when (value) {
        null -> out.append("null")
        is String -> {
            out.append('"')
            value.forEach { c ->
                when (c) {
                    '"' -> out.append("\\\""); '\\' -> out.append("\\\\")
                    '\n' -> out.append("\\n"); '\r' -> out.append("\\r"); '\t' -> out.append("\\t")
                    else -> if (c < ' ') out.append(String.format("\\u%04x", c.code)) else out.append(c)
                }
            }
            out.append('"')
        }
        is Boolean, is Int, is Long -> out.append(value.toString())
        is Number -> value.toDouble().let { if (it.isFinite()) out.append(if (it == Math.floor(it) && kotlin.math.abs(it) < 1e15) it.toLong().toString() else it.toString()) else out.append("null") }
        is Map<*, *> -> {
            out.append('{')
            value.entries.forEachIndexed { i, (k, v) -> if (i > 0) out.append(','); writeJson(k.toString(), out); out.append(':'); writeJson(v, out) }
            out.append('}')
        }
        is List<*> -> {
            out.append('[')
            value.forEachIndexed { i, v -> if (i > 0) out.append(','); writeJson(v, out) }
            out.append(']')
        }
        else -> writeJson(value.toString(), out)
    }
}

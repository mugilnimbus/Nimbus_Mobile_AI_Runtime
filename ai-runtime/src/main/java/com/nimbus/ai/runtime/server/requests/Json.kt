package com.nimbus.ai.runtime.server.requests

import java.util.UUID

/** A small JSON reader that keeps object keys in document order, unlike some JSONObject builds. */
internal class MiniJson(private val text: String) {
    private var i = 0

    fun parse(): Any? {
        val value = readValue()
        skipWs()
        require(i == text.length) { "Trailing text in JSON" }
        return value
    }

    private fun skipWs() { while (i < text.length && text[i].isWhitespace()) i++ }

    private fun readValue(): Any? {
        skipWs()
        require(i < text.length) { "Unexpected end of JSON" }
        return when (val c = text[i]) {
            '{' -> readObject()
            '[' -> readArray()
            '"' -> readString()
            't' -> word("true", true)
            'f' -> word("false", false)
            'n' -> word("null", null)
            else -> if (c == '-' || c.isDigit()) readNumber() else throw IllegalArgumentException("Bad JSON at $i")
        }
    }

    private fun word(w: String, value: Any?): Any? {
        require(text.startsWith(w, i)) { "Bad JSON at $i" }
        i += w.length
        return value
    }

    private fun readObject(): Map<String, Any?> {
        val map = LinkedHashMap<String, Any?>()
        i++
        skipWs()
        if (text.getOrNull(i) == '}') { i++; return map }
        while (true) {
            skipWs()
            val key = readString()
            skipWs()
            require(text.getOrNull(i) == ':') { "Expected : at $i" }
            i++
            map[key] = readValue()
            skipWs()
            when (text.getOrNull(i)) {
                ',' -> i++
                '}' -> { i++; return map }
                else -> throw IllegalArgumentException("Expected , or } at $i")
            }
        }
    }

    private fun readArray(): List<Any?> {
        val list = mutableListOf<Any?>()
        i++
        skipWs()
        if (text.getOrNull(i) == ']') { i++; return list }
        while (true) {
            list += readValue()
            skipWs()
            when (text.getOrNull(i)) {
                ',' -> i++
                ']' -> { i++; return list }
                else -> throw IllegalArgumentException("Expected , or ] at $i")
            }
        }
    }

    private fun readString(): String {
        require(text.getOrNull(i) == '"') { "Expected string at $i" }
        i++
        val out = StringBuilder()
        while (true) {
            val c = text.getOrNull(i++) ?: throw IllegalArgumentException("Unterminated string")
            when (c) {
                '"' -> return out.toString()
                '\\' -> when (val e = text.getOrNull(i++)) {
                    'n' -> out.append('\n'); 't' -> out.append('\t'); 'r' -> out.append('\r')
                    'b' -> out.append('\b'); 'f' -> out.append('\u000c')
                    'u' -> { out.append(text.substring(i, i + 4).toInt(16).toChar()); i += 4 }
                    null -> throw IllegalArgumentException("Bad escape")
                    else -> out.append(e)
                }
                else -> out.append(c)
            }
        }
    }

    private fun readNumber(): Number {
        val start = i
        while (i < text.length && (text[i].isDigit() || text[i] in "+-.eE")) i++
        val raw = text.substring(start, i)
        return raw.toLongOrNull() ?: raw.toDouble()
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

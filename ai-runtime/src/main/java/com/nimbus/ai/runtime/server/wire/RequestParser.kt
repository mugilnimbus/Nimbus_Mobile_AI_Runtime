package com.nimbus.ai.runtime.server.wire

import com.nimbus.ai.api.NimbusErrorCode
import com.nimbus.ai.runtime.server.requests.ChatOwner
import com.nimbus.ai.runtime.server.requests.EmbeddingRequest
import com.nimbus.ai.runtime.server.requests.Media
import com.nimbus.ai.runtime.server.requests.MediaKind
import com.nimbus.ai.runtime.server.requests.ServerFailure
import com.nimbus.ai.runtime.server.requests.ServerRequest
import com.nimbus.ai.runtime.server.requests.ServerTool
import com.nimbus.ai.runtime.server.requests.ServerToolCall
import com.nimbus.ai.runtime.server.requests.ServerTurn
import com.nimbus.ai.runtime.server.requests.checkedTimeout
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/** Turns the request JSON of the contract into a [ServerRequest], or refuses it and names the wrong field. */
internal object RequestParser {
    private val fields = setOf(
        "instructions", "input", "tools", "tool_choice", "response_schema", "max_output_tokens", "temperature", "top_p", "top_k",
        "seed", "reasoning_tokens", "conversation_key", "priority", "timeout_ms"
    )

    private val embeddingFields = setOf("input", "dimensions", "priority", "timeout_ms")
    private val dimensions = setOf(128, 256, 512, 768)

    /** @param files how many attachments came with the request. */
    fun parse(text: String, files: Int = 0): ServerRequest = checked(text) { read(it, files) }
    fun parseEmbeddings(text: String, files: Int = 0): EmbeddingRequest = checked(text) { readEmbeddings(it, files) }

    private fun <T> checked(text: String, read: (JSONObject) -> T): T = try {
        if (nesting(text) > MAX_NESTING) invalid("The JSON has more than $MAX_NESTING levels")
        read(JSONObject(text))
    } catch (error: JSONException) {
        // The library's message can quote the request, so it is not passed on.
        invalid("The request is not valid JSON, or a field has the wrong type")
    }

    /** The parser calls itself for each level, so a very deep text would end the server process. */
    private fun nesting(text: String): Int {
        var level = 0
        var deepest = 0
        var quoted = false
        var escaped = false
        for (character in text) when {
            escaped -> escaped = false
            quoted -> when (character) { '\\' -> escaped = true; '"' -> quoted = false }
            character == '"' -> quoted = true
            character == '{' || character == '[' -> deepest = maxOf(deepest, ++level)
            character == '}' || character == ']' -> level--
        }
        return deepest
    }

    private val mediaTypes = mapOf("input_image" to MediaKind.IMAGE, "input_audio" to MediaKind.AUDIO)
    private const val NOBODY = -1
    private const val MAX_NESTING = 64
    private const val MAX_INPUTS = 64
    /** The time and the memory grow much faster than the number of pictures in one vector. */
    private const val MAX_PICTURES = 8
    private const val MAX_TEXT_CHARACTERS = 8_000

    private fun JSONObject.allow(known: Set<String>) {
        keys().asSequence().firstOrNull { it !in known }?.let { unsupported("Unknown field: ${it.take(64)}") }
    }

    private fun readEmbeddings(json: JSONObject, files: Int): EmbeddingRequest {
        json.allow(embeddingFields)
        val input = json.optJSONArray("input") ?: invalid("input must be a list")
        if (input.length() == 0) invalid("input is empty")
        if (input.length() > MAX_INPUTS) tooLarge("input has more than $MAX_INPUTS items")
        val inputs = input.objects("input").mapIndexed { index, item ->
            item.allow(setOf("content"))
            val one = ServerTurn.User(content(item, "input_text"), media(item))
            if (one.text.isBlank() && one.media.isEmpty()) invalid("Input $index is empty")
            if (one.text.length > MAX_TEXT_CHARACTERS) tooLarge("Input $index has more than $MAX_TEXT_CHARACTERS characters")
            if (one.media.count { it.kind == MediaKind.IMAGE } > MAX_PICTURES) tooLarge("Input $index has more than $MAX_PICTURES pictures")
            one
        }
        checkFiles(inputs, files)
        val size = json.whole("dimensions", 768, 1..768).toInt()
        if (size !in dimensions) invalid("dimensions must be ${dimensions.joinToString()}")
        return EmbeddingRequest(inputs, size, timeout(json), background(json))
    }

    private fun timeout(json: JSONObject) = checkedTimeout(json.whole("timeout_ms", 240_000, 0..Int.MAX_VALUE))

    private fun background(json: JSONObject): Boolean = when (json.text("priority", 16) ?: "interactive") {
        "interactive" -> false
        "background" -> true
        else -> unsupported("priority must be interactive or background")
    }

    private fun read(json: JSONObject, files: Int): ServerRequest {
        json.allow(fields)
        val instructions = json.text("instructions", 32_000)
        val tools = tools(json)
        val schema = if (json.isNull("response_schema")) null else (json.opt("response_schema") as? JSONObject)?.toString()
            ?: invalid("response_schema must be an object")
        if (schema != null && schema.length > 16_000) tooLarge("response_schema has more than 16,000 characters")
        if (schema != null && tools.isNotEmpty()) unsupported("response_schema and tools cannot be used together")
        val choice = json.text("tool_choice", 16) ?: "auto"
        if (choice != "auto" && choice != "none") unsupported("tool_choice must be auto or none")
        schema?.let(ReplySchema::check)
        val key = json.text("conversation_key", 64)
        val (turns, items) = turns(json.optJSONArray("input") ?: invalid("input must be a list"))
        checkFiles(turns, files)
        return ServerRequest(
            instructions = instructions,
            turns = turns,
            tools = if (choice == "none") emptyList() else tools,
            responseSchema = schema,
            maxOutputTokens = json.whole("max_output_tokens", 1_024, 32..8_192).toInt(),
            temperature = json.decimal("temperature", 0.7, 0.0, 2.0),
            topP = json.decimal("top_p", 0.95, 0.01, 1.0),
            topK = json.whole("top_k", 40, 1..128).toInt(),
            seed = if (json.isNull("seed")) null else json.whole("seed", 0, Int.MIN_VALUE..Int.MAX_VALUE).toInt(),
            timeoutMs = timeout(json),
            background = background(json),
            reasoningTokens = json.whole("reasoning_tokens", 0, 0..8_192).toInt(),
            // The gate puts the real user ID in: the request cannot say who sent it.
            chat = key?.takeIf { it.isNotEmpty() }?.let { ChatOwner(NOBODY, it) },
            inputItems = items
        )
    }

    /** Each attachment is one picture or one sound of the conversation. */
    private fun checkFiles(turns: List<ServerTurn>, files: Int) {
        val used = turns.filterIsInstance<ServerTurn.User>().flatMap { it.media }
        used.firstOrNull { it.file >= files }?.let { invalid("file ${it.file} is not among the $files attachments") }
        if (used.distinctBy { it.file }.size != used.size) invalid("Two parts of the input use the same file")
        if (used.size != files) invalid("An attachment is not used in the input")
    }

    private fun tools(json: JSONObject): List<ServerTool> {
        if (json.isNull("tools")) return emptyList()
        val list = json.optJSONArray("tools") ?: invalid("tools must be a list")
        if (list.length() > 64 || list.toString().length > 64_000) tooLarge("tools has more than 64 functions or 64,000 characters")
        val tools = list.objects("tools").map { item ->
            if (item.optString("type") != "function") unsupported("Each tool must have the type function")
            val name = item.text("name", 128)?.takeIf { it.isNotBlank() } ?: invalid("Each tool needs a name")
            ServerTool(name, item.text("description", 64_000).orEmpty(), (item.optJSONObject("parameters") ?: JSONObject().put("type", "object")).toString())
        }
        if (tools.distinctBy { it.name }.size != tools.size) invalid("Two tools have the same name")
        return tools
    }

    /** The turns, and the position of the first item of each one. */
    private fun turns(input: JSONArray): Pair<List<ServerTurn>, List<Int>> {
        val turns = mutableListOf<ServerTurn>()
        val items = mutableListOf<Int>()
        val calls = mutableMapOf<String, String>()
        input.objects("input").forEachIndexed { index, item ->
            when (item.optString("type")) {
                "message" -> when (item.optString("role")) {
                    "user" -> turns += ServerTurn.User(content(item, "input_text"), media(item))
                    "assistant" -> turns += ServerTurn.Assistant(content(item, "output_text"))
                    else -> unsupported("The role of a message must be user or assistant")
                }
                "function_call" -> {
                    val call = ServerToolCall(
                        item.text("call_id", 128) ?: invalid("function_call needs call_id"),
                        item.text("name", 128) ?: invalid("function_call needs name"),
                        item.text("arguments", 1_048_576) ?: invalid("function_call needs arguments")
                    )
                    runCatching { JSONObject(call.arguments) }.getOrElse { invalid("The arguments of a function_call must be a JSON object") }
                    if (calls.put(call.callId, call.name) != null) invalid("Two function_call items have the same call_id")
                    val last = turns.lastOrNull()
                    if (last is ServerTurn.Assistant) turns[turns.lastIndex] = last.copy(calls = last.calls + call)
                    else turns += ServerTurn.Assistant("", listOf(call))
                }
                "function_call_output" -> {
                    val id = item.text("call_id", 128) ?: invalid("function_call_output needs call_id")
                    val name = calls[id] ?: invalid("function_call_output has a call_id without an earlier function_call")
                    turns += ServerTurn.ToolResult(id, name, item.text("output", 1_048_576) ?: invalid("function_call_output needs output"))
                }
                else -> unsupported("Unknown input type: ${item.optString("type").take(64)}")
            }
            if (turns.size > items.size) items += index
        }
        if (turns.isEmpty() || turns.last() is ServerTurn.Assistant) invalid("The last input item must be a user message or a tool result")
        return turns to items
    }

    private fun content(item: JSONObject, textType: String): String {
        val parts = item.optJSONArray("content") ?: invalid("A message needs a content list")
        return parts.objects("content").mapNotNull { part ->
            when (val type = part.optString("type")) {
                textType -> part.text("text", 1_048_576) ?: invalid("$textType needs text")
                in mediaTypes -> if (textType == "input_text") null else unsupported("A message of the assistant holds only text")
                else -> unsupported("Unknown content type: ${type.take(64)}")
            }
        }.joinToString("\n")
    }

    private fun media(item: JSONObject): List<Media> = item.getJSONArray("content").objects("content").mapNotNull { part ->
        mediaTypes[part.optString("type")]?.let { kind ->
            if (part.isNull("file")) invalid("${part.optString("type")} needs file")
            Media(kind, part.whole("file", 0, 0..Int.MAX_VALUE).toInt())
        }
    }

    private fun JSONArray.objects(name: String): List<JSONObject> =
        (0 until length()).map { optJSONObject(it) ?: invalid("Each item of $name must be an object") }

    private fun JSONObject.text(name: String, limit: Int): String? {
        if (isNull(name)) return null
        val value = opt(name) as? String ?: invalid("$name must be text")
        if (value.length > limit) tooLarge("$name has more than $limit characters")
        return value
    }

    private fun JSONObject.whole(name: String, default: Long, range: IntRange): Long {
        if (isNull(name)) return default
        val value = when (val raw = opt(name)) { is Int -> raw.toLong(); is Long -> raw; else -> invalid("$name must be a whole number") }
        if (value < range.first || value > range.last) invalid("$name must be ${range.first} to ${range.last}")
        return value
    }

    private fun JSONObject.decimal(name: String, default: Double, low: Double, high: Double): Double {
        if (isNull(name)) return default
        val value = (opt(name) as? Number)?.toDouble() ?: invalid("$name must be a number")
        if (value.isNaN() || value < low || value > high) invalid("$name must be $low to $high")
        return value
    }

    private fun invalid(message: String): Nothing = throw ServerFailure(NimbusErrorCode.INVALID_REQUEST, message)
    private fun unsupported(message: String): Nothing = throw ServerFailure(NimbusErrorCode.UNSUPPORTED_OPTION, message)
    private fun tooLarge(message: String): Nothing = throw ServerFailure(NimbusErrorCode.INPUT_TOO_LARGE, message)
}

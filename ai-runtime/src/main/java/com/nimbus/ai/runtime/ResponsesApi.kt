package com.nimbus.ai.runtime

import android.content.Context
import com.nimbus.ai.contract.InferenceProtocol
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * The OpenAI Responses API: `POST /v1/responses` and `DELETE /v1/responses/{id}`.
 *
 * A request without `previous_response_id` opens a session from `instructions`, `tools` and the
 * earlier `input` items. A request with it continues that session with new user messages or
 * `function_call_output` items. The runtime keeps the chat, so a client sends only what is new.
 */
internal class ResponsesApi(private val context: Context, private val engine: RuntimeEngine, private val server: LocalEndpointServer) {
    /** The newest response of each open session, so `previous_response_id` finds its chat. */
    private val latest = ConcurrentHashMap<String, RuntimeSessionKey>()
    private val latestBySession = ConcurrentHashMap<RuntimeSessionKey, String>()

    private sealed interface Item {
        class Message(val role: String, val content: Any?) : Item
        class FunctionCall(val callId: String, val name: String, val arguments: String) : Item
        class FunctionOutput(val callId: String, val output: String) : Item
    }

    fun create(body: JSONObject, grant: EndpointGrant, response: LocalEndpointServer.Response) {
        server.requireScope(grant, EndpointScope.CHAT)
        val items = parseInput(body.opt("input"))
        val previous = body.optString("previous_response_id").takeIf { it.isNotBlank() }
        val files = mutableListOf<File>()
        var opened: RuntimeSessionKey? = null
        try {
            val key: RuntimeSessionKey
            val fresh: List<Item>
            if (previous != null) {
                key = latest[previous]?.takeIf { it.ownerUid == grant.uid }
                    ?: throw invalid("previous_response_not_found", "previous_response_id is unknown, superseded or closed", 404)
                fresh = items
            } else {
                // The new turn is the last user message, or the tool results at the end.
                val trailingOutputs = items.takeLastWhile { it is Item.FunctionOutput }
                fresh = trailingOutputs.ifEmpty { listOfNotNull(items.lastOrNull()?.takeIf { it is Item.Message && it.role == "user" }) }
                val earlier = items.dropLast(fresh.size)
                val instructions = (listOf(body.optString("instructions")) +
                    earlier.filterIsInstance<Item.Message>().filter { it.role == "system" || it.role == "developer" }.map { server.textOf(it.content) })
                    .filter { it.isNotBlank() }.joinToString("\n\n")
                val capabilities = buildSet {
                    add(ModelCapability.TEXT)
                    fresh.filterIsInstance<Item.Message>().forEach { addAll(server.userContent(LocalEndpointServer.ChatTurn("user", it.content), grant, files).capabilities) }
                }
                val sessionId = UUID.randomUUID().toString()
                key = RuntimeSessionKey(grant.uid, sessionId)
                val config = buildSessionConfig(context, grant.uid, sessionConfig(sessionId, body, grant, instructions, capabilities))
                    .copy(tools = parseTools(body.optJSONArray("tools")))
                engine.openSession(config)
                opened = key
                val history = historyOf(earlier.filterNot { it is Item.Message && (it.role == "system" || it.role == "developer") })
                // Only the opening user messages (the app's background facts) are pinned; an earlier chat the app
                // carried over from another engine may be compacted like any other history when the context fills.
                engine.seedTurns(key, history, pinnedTurns = openingTurns(history))
            }
            if (fresh.isEmpty()) throw invalid("missing_input", "input must end with a user message or function_call_output items")
            if (fresh.size > 1) engine.appendTurns(key, fresh.dropLast(1).map { sessionMessage(it, grant, files) })
            val message = sessionMessage(fresh.last(), grant, files)
            run(key, previous, body, message, response)
            opened = null
        } finally {
            files.forEach { it.delete() }
            opened?.let { runBlocking { engine.closeSession(it) } }
        }
    }

    fun delete(id: String, grant: EndpointGrant, response: LocalEndpointServer.Response) {
        server.requireScope(grant, EndpointScope.CHAT)
        val key = latest[id]?.takeIf { it.ownerUid == grant.uid } ?: throw invalid("not_found", "No open response with that id", 404)
        latest.remove(id)
        latestBySession.remove(key)
        runBlocking { engine.closeSession(key) }
        response.json(200, JSONObject().put("id", id).put("object", "response.deleted").put("deleted", true))
    }

    private fun run(key: RuntimeSessionKey, previous: String?, body: JSONObject, message: RuntimeSessionMessage, response: LocalEndpointServer.Response) {
        val id = "resp_" + UUID.randomUUID().toString().replace("-", "")
        val messageId = "msg_" + UUID.randomUUID().toString().replace("-", "").take(24)
        val created = System.currentTimeMillis() / 1000
        val stream = body.optBoolean("stream", false)
        if (stream) {
            response.startEvents()
            response.event(JSONObject().put("type", "response.created")
                .put("response", JSONObject().put("id", id).put("object", "response").put("created_at", created).put("status", "in_progress")))
        }
        val result = runBlocking {
            engine.sendSessionMessage(key, message) { delta ->
                if (stream) response.event(JSONObject().put("type", "response.output_text.delta").put("item_id", messageId)
                    .put("output_index", 0).put("content_index", 0).put("delta", delta))
            }
        }
        remember(id, key)
        // The final event keeps the name response.completed: 1.x clients read response.incomplete as a failure.
        val status = if (result.cutOff) "incomplete" else "completed"
        val output = JSONArray()
        if (result.text.isNotBlank()) output.put(JSONObject().put("type", "message").put("id", messageId).put("status", status).put("role", "assistant")
            .put("content", JSONArray().put(JSONObject().put("type", "output_text").put("text", result.text).put("annotations", JSONArray()))))
        result.toolCalls.forEach { call ->
            output.put(JSONObject().put("type", "function_call").put("id", "fc_" + call.id.removePrefix("call_")).put("call_id", call.id)
                .put("name", call.name).put("arguments", call.argumentsJson).put("status", "completed"))
        }
        val full = JSONObject()
            .put("id", id).put("object", "response").put("created_at", created).put("status", status)
            .put("incomplete_details", if (result.cutOff) JSONObject().put("reason", "max_output_tokens") else JSONObject.NULL)
            .put("model", result.modelId).put("previous_response_id", previous ?: JSONObject.NULL)
            .put("output", output).put("output_text", result.text)
            .put("usage", JSONObject()
                .put("input_tokens", result.promptTokens)
                .put("input_tokens_details", JSONObject().put("cached_tokens", result.cachedPromptTokens))
                .put("output_tokens", result.outputTokens)
                .put("total_tokens", result.promptTokens + result.outputTokens))
            .put("nimbus", JSONObject().put("backend", result.backend).put("model_name", result.modelName).put("context_tokens", result.estimatedContextTokens)
                .put("context_limit", result.contextLimit).put("generation_ms", result.generationMilliseconds))
        if (stream) {
            for (index in 0 until output.length()) {
                output.optJSONObject(index)?.takeIf { it.optString("type") == "function_call" }?.let { item ->
                    response.event(JSONObject().put("type", "response.output_item.done").put("output_index", index).put("item", item))
                }
            }
            response.event(JSONObject().put("type", "response.completed").put("response", full))
            response.done()
        } else {
            response.json(200, full)
        }
    }

    /** Points the session at its newest response; older ids of the session stop working. */
    private fun remember(id: String, key: RuntimeSessionKey) {
        latestBySession.put(key, id)?.let(latest::remove)
        latest[id] = key
        if (latest.size > MAX_REMEMBERED) latest.entries.removeIf { (_, session) -> runCatching { engine.sessionStatus(session) }.isFailure }
    }

    private fun sessionMessage(item: Item, grant: EndpointGrant, files: MutableList<File>): RuntimeSessionMessage = when (item) {
        is Item.FunctionOutput -> {
            if (item.output.length > MAX_MESSAGE_CHARACTERS) throw invalid("output_too_long", "A function_call_output is longer than $MAX_MESSAGE_CHARACTERS characters")
            RuntimeSessionMessage(UUID.randomUUID().toString(), InferenceProtocol.ROLE_TOOL, item.output, item.callId)
        }
        is Item.Message -> {
            if (item.role != "user") throw invalid("invalid_input", "New input must be user messages or function_call_output items")
            val content = server.userContent(LocalEndpointServer.ChatTurn("user", item.content), grant, files)
            RuntimeSessionMessage(UUID.randomUUID().toString(), InferenceProtocol.ROLE_USER, content.text, null, content.attachments)
        }
        is Item.FunctionCall -> throw invalid("invalid_input", "New input must be user messages or function_call_output items")
    }

    /** Earlier input items as session history: assistant text and its function calls form one model turn. */
    private fun historyOf(items: List<Item>): List<RuntimeHistoryMessage> {
        val turns = mutableListOf<RuntimeHistoryMessage>()
        items.forEach { item ->
            when (item) {
                is Item.Message -> when (item.role) {
                    "user" -> turns += RuntimeHistoryMessage("user", server.textOf(item.content))
                    "assistant" -> turns += RuntimeHistoryMessage(RUNTIME_HISTORY_MODEL_ROLE, server.textOf(item.content))
                    else -> throw invalid("invalid_role", "Unknown input role ${item.role}")
                }
                is Item.FunctionCall -> {
                    val call = ToolCallItem(item.callId, item.name, item.arguments.ifBlank { "{}" })
                    val last = turns.lastOrNull()
                    if (last != null && last.role == RUNTIME_HISTORY_MODEL_ROLE) turns[turns.lastIndex] = last.copy(toolCalls = last.toolCalls + call)
                    else turns += RuntimeHistoryMessage(RUNTIME_HISTORY_MODEL_ROLE, "", listOf(call))
                }
                is Item.FunctionOutput -> {
                    val call = turns.flatMap { it.toolCalls }.lastOrNull { it.id == item.callId }
                        ?: throw invalid("unknown_call_id", "function_call_output ${item.callId} has no matching function_call")
                    turns += RuntimeHistoryMessage(ROLE_TOOL_TURN, item.output, toolCallId = call.id, toolName = call.name)
                }
            }
        }
        if (turns.size > MAX_INPUT_ITEMS || turns.sumOf { it.characters } > MAX_HISTORY_CHARACTERS) {
            throw invalid("input_too_long", "Send at most $MAX_INPUT_ITEMS items and $MAX_HISTORY_CHARACTERS characters; continue with previous_response_id")
        }
        return turns
    }

    private fun parseInput(input: Any?): List<Item> = when (input) {
        is String -> listOf(Item.Message("user", input))
        is JSONArray -> (0 until input.length()).map { index ->
            val item = input.optJSONObject(index) ?: throw invalid("invalid_input", "Each input item must be an object")
            when (item.optString("type", "message")) {
                "message" -> Item.Message(item.optString("role", "user"), item.opt("content"))
                "function_call" -> Item.FunctionCall(item.optString("call_id"), item.optString("name"), item.optString("arguments"))
                "function_call_output" -> Item.FunctionOutput(item.optString("call_id"),
                    item.opt("output").let { if (it is String) it else it?.toString().orEmpty() })
                else -> throw invalid("unsupported_input", "Input item type ${item.optString("type")} is not supported")
            }
        }
        else -> throw invalid("missing_input", "input is required")
    }

    private fun parseTools(tools: JSONArray?): List<ToolSpec> {
        if (tools == null || tools.length() == 0) return emptyList()
        if (tools.length() > MAX_TOOLS || tools.toString().length > MAX_TOOLS_CHARACTERS) {
            throw invalid("too_many_tools", "Send at most $MAX_TOOLS tools and $MAX_TOOLS_CHARACTERS characters of tool definitions")
        }
        val specs = (0 until tools.length()).map { index ->
            val tool = tools.optJSONObject(index) ?: throw invalid("invalid_tool", "Each tool must be an object")
            if (tool.optString("type") != "function") throw invalid("unsupported_tool", "Only function tools are supported")
            // The Responses API puts the fields on the tool; Chat Completions nests them under "function".
            val function = tool.optJSONObject("function") ?: tool
            val name = function.optString("name")
            if (!validToolName(name)) throw invalid("invalid_tool", "Tool names use 1-64 letters, digits, _ or -")
            val parameters = function.optJSONObject("parameters") ?: JSONObject().put("type", "object").put("properties", JSONObject())
            ToolSpec(name, function.optString("description"), parameters.toString())
        }
        if (specs.map { it.name }.toSet().size != specs.size) throw invalid("invalid_tool", "Tool names must be unique")
        return specs
    }

    private fun sessionConfig(sessionId: String, body: JSONObject, grant: EndpointGrant, instructions: String, capabilities: Set<ModelCapability>) = JSONObject()
        .put(InferenceProtocol.FIELD_SESSION_ID, sessionId)
        .put(InferenceProtocol.FIELD_CLIENT_NAME, grant.appLabel.ifBlank { grant.packageName }.take(120))
        .put(InferenceProtocol.FIELD_SYSTEM_PROMPT, instructions.ifBlank { DEFAULT_INSTRUCTIONS })
        .put(InferenceProtocol.FIELD_CAPABILITIES, JSONArray(capabilities.map { it.name }))
        .apply {
            if (body.has("max_output_tokens")) put(InferenceProtocol.FIELD_MAX_OUTPUT_TOKENS, body.optInt("max_output_tokens"))
            if (body.has("temperature")) put(InferenceProtocol.FIELD_TEMPERATURE, body.optDouble("temperature"))
            if (body.has("top_p")) put(InferenceProtocol.FIELD_TOP_P, body.optDouble("top_p"))
            body.optJSONObject("text")?.optJSONObject("format")?.takeIf { it.optString("type") == "json_schema" }?.optJSONObject("schema")
                ?.let { put(InferenceProtocol.FIELD_RESPONSE_SCHEMA, it.toString()) }
        }

    private fun invalid(code: String, message: String, status: Int = 400) =
        LocalEndpointServer.HttpError(status, "invalid_request_error", code, message)

    private companion object {
        const val MAX_TOOLS = 64
        const val MAX_TOOLS_CHARACTERS = 64_000
        const val MAX_INPUT_ITEMS = 200
        const val MAX_HISTORY_CHARACTERS = 200_000
        const val MAX_REMEMBERED = 256
        const val DEFAULT_INSTRUCTIONS = "You are a helpful, accurate, private on-device assistant."
    }
}

/** A function name the model and the Responses API both accept. */
internal fun validToolName(name: String): Boolean = name.matches(Regex("[A-Za-z0-9_-]{1,64}"))

/** The leading user turns of a seeded history: the background a client opens every chat with. */
internal fun openingTurns(history: List<RuntimeHistoryMessage>): Int = history.takeWhile { it.role == "user" }.size

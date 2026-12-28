package com.nimbus.ai.runtime.server

import com.nimbus.ai.runtime.server.requests.Answer
import com.nimbus.ai.runtime.server.requests.EmbeddingRequest
import com.nimbus.ai.runtime.server.requests.Media
import com.nimbus.ai.runtime.server.requests.MediaKind
import com.nimbus.ai.runtime.server.requests.ServerFailure
import com.nimbus.ai.runtime.server.requests.ServerTurn
import com.nimbus.ai.runtime.server.requests.TokenUsage
import com.nimbus.ai.runtime.server.wire.EventStream
import com.nimbus.ai.runtime.server.wire.RequestParser
import java.io.File
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** NFR-015: this server and any client of API version 2 understand each other. The SDK's tests read the same files. */
class ContractExamplesTest {
    private fun file(name: String) = File("../ai-contract/fixtures/v2/$name.json").readText()

    @Test fun `the server accepts the request with every field`() {
        val request = RequestParser.parse(file("request-full"), 2)
        assertEquals(listOf(512, 20, 7, 256), listOf(request.maxOutputTokens, request.topK, request.seed, request.reasoningTokens))
        assertEquals(120_000, request.timeoutMs)
        assertTrue(request.background)
        assertEquals(1, request.tools.size)
        assertEquals("find_entry", (request.turns.last() as ServerTurn.ToolResult).toolName)
    }

    @Test fun `the server accepts the other requests`() {
        assertTrue(RequestParser.parse(file("request-schema")).responseSchema!!.contains("fruits"))
        assertEquals(EmbeddingRequest(listOf(ServerTurn.User("coffee"), ServerTurn.User("train", listOf(Media(MediaKind.IMAGE, 0), Media(MediaKind.AUDIO, 1)))), 256, 9_000, true), RequestParser.parseEmbeddings(file("request-embeddings"), 2))
    }

    @Test fun `the server writes every event`() {
        assertWritten(JSONArray(file("events")).let { list -> (0 until list.length()).map(list::getJSONObject) }) {
            queued(2); loading("Gemma 4 E4B"); started(); reasoning("Hm"); text("Hello")
            toolCall("call_1", "find_entry", "{\"amount\":4.5}")
            complete(Answer(Answer.TOOL_CALLS, TokenUsage(1_510, 1_459, 38, 1_548, 8_192, leftOutTurns = 4), "gemma-4-e4b-it", "GPU"))
        }
        assertWritten(listOf(JSONObject(file("event-failed")))) { fail(ServerFailure("CONTEXT_EXCEEDED", "Too long", requiredTokens = 9_001, contextTokens = 8_192)) }
        assertWritten(listOf(JSONObject(file("event-busy")))) { fail(ServerFailure("BUSY", "Full", retryAfterMs = 2_000)) }
        assertWritten(listOf(JSONObject(file("event-cancelled")))) { cancelled() }
    }

    private fun assertWritten(expected: List<JSONObject>, write: EventStream.() -> Unit) {
        val sent = mutableListOf<JSONObject>()
        EventStream("r", { sent += JSONObject(it).apply { remove("requestId"); remove("sequence") } }) { }.write()
        assertEquals(expected.map(::plain), sent.map(::plain))
    }

    /** The same text for the same JSON, whatever the order of the fields and the way a number is written. */
    private fun plain(value: Any?): String = when (value) {
        is JSONObject -> value.keys().asSequence().sorted().joinToString(",", "{", "}") { "$it:${plain(value[it])}" }
        is JSONArray -> (0 until value.length()).joinToString(",", "[", "]") { plain(value[it]) }
        is Number -> value.toDouble().toString()
        else -> value.toString()
    }
}

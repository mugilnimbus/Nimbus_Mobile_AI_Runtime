package com.nimbus.ai.sdk

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File

/** NFR-015: this SDK and any server of API version 2 understand each other. The server's tests read the same files. */
class ContractExamplesTest {
    private fun file(name: String) = File("../ai-contract/fixtures/v2/$name.json").readText()
    private fun event(name: String) = Wire.event(JSONObject(file(name)))
    private fun assertSame(name: String, written: String) = assertEquals(plain(JSONObject(file(name))), plain(JSONObject(written)))

    /** The same text for the same JSON, whatever the order of the fields and the way a number is written. */
    private fun plain(value: Any?): String = when (value) {
        is JSONObject -> value.keys().asSequence().sorted().joinToString(",", "{", "}") { "$it:${plain(value[it])}" }
        is JSONArray -> (0 until value.length()).joinToString(",", "[", "]") { plain(value[it]) }
        is Number -> value.toDouble().toString()
        else -> value.toString()
    }

    @Test fun `the SDK writes the request with every field`() = assertSame("request-full", Wire.request(NimbusRequest(
        conversation = listOf(
            Turn.User("What does this receipt say?", listOf(Attachment.image(byteArrayOf(1)), Attachment.audio(byteArrayOf(2)))), Turn.Assistant("I look."),
            Turn.ToolCall("call_1", "find_entry", "{\"amount\":4.5}"), Turn.ToolResult("call_1", "{\"found\":false}")
        ),
        instructions = "Answer from the tool results only.",
        tools = listOf(Tool("find_entry", "Finds an entry by amount", """{"type":"object","properties":{"amount":{"type":"number"}},"required":["amount"]}""")),
        maxOutputTokens = 512, temperature = 0.2, topP = 0.9, topK = 20, seed = 7, reasoningTokens = 256, conversationKey = "chat-42", priority = Priority.BACKGROUND, timeoutMs = 120_000
    )))

    @Test fun `the SDK writes the request with a schema`() = assertSame("request-schema", Wire.request(NimbusRequest(
        listOf(Turn.User("List two fruits")), toolChoice = ToolChoice.NONE, responseSchema = JSONObject(file("request-schema")).getJSONObject("response_schema").toString()
    )))

    @Test fun `the SDK writes the request for vectors`() =
        assertSame("request-embeddings", Wire.embeddingRequest(listOf(EmbeddingInput("coffee"), EmbeddingInput("train", listOf(Attachment.image(byteArrayOf(1)), Attachment.audio(byteArrayOf(2))))), 256, Priority.BACKGROUND, 9_000))

    @Test fun `the SDK reads every event`() {
        val events = JSONArray(file("events")).let { list -> (0 until list.length()).map { Wire.event(list.getJSONObject(it)) } }
        assertEquals(listOf(
            NimbusEvent.Queued(2), NimbusEvent.Loading("Gemma 4 E4B"), NimbusEvent.Started, NimbusEvent.ReasoningDelta("Hm"), NimbusEvent.TextDelta("Hello"),
            NimbusEvent.ToolCall("call_1", "find_entry", "{\"amount\":4.5}"),
            NimbusEvent.Completed(FinishReason.TOOL_CALLS, Usage(1_510, 1_459, 38, 1_548, 8_192, leftOutTurns = 4), "gemma-4-e4b-it", "GPU")
        ), events)
        assertEquals(NimbusEvent.Failed(NimbusError("CONTEXT_EXCEEDED", "Too long", false, null, 9_001, 8_192)), event("event-failed"))
        assertEquals(NimbusEvent.Failed(NimbusError("BUSY", "Full", true, 2_000)), event("event-busy"))
        assertEquals(NimbusEvent.Cancelled, event("event-cancelled"))
    }
}

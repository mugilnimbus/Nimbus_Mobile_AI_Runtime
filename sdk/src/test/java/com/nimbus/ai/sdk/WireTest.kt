package com.nimbus.ai.sdk

import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** sdk: the JSON of docs/API.md in both directions. */
class WireTest {
    @Test fun `a request holds the whole conversation in order`() {
        val json = JSONObject(Wire.request(NimbusRequest(
            listOf(Turn.User("find it"), Turn.ToolCall("c1", "find", "{\"a\":1}"), Turn.ToolResult("c1", "none"), Turn.Assistant("No"), Turn.User("ok")),
            tools = listOf(Tool("find", "Finds", """{"type":"object"}"""))
        )))
        val input = json.getJSONArray("input")
        assertEquals(listOf("message", "function_call", "function_call_output", "message", "message"), (0 until 5).map { input.getJSONObject(it).getString("type") })
        assertEquals("find", json.getJSONArray("tools").getJSONObject(0).getString("name"))
        assertEquals("interactive", json.getString("priority"))
    }

    @Test fun `attachments are numbered over the whole conversation`() {
        val request = NimbusRequest(listOf(Turn.User("a", listOf(Attachment.image(byteArrayOf(1)))), Turn.Assistant("b"), Turn.User("c", listOf(Attachment.audio(byteArrayOf(2)), Attachment.image(byteArrayOf(3))))))
        val input = JSONObject(Wire.request(request)).getJSONArray("input")
        val parts = (0 until 3).flatMap { turn -> input.getJSONObject(turn).getJSONArray("content").let { list -> (0 until list.length()).map(list::getJSONObject) } }.filter { it.has("file") }
        assertEquals(listOf("input_image" to 0, "input_audio" to 1, "input_image" to 2), parts.map { it.getString("type") to it.getInt("file") })
        assertEquals(listOf<Byte>(1, 2, 3), Wire.attachments(request).map { it.bytes.single() })
    }

    @Test fun `counts that are missing stay unknown`() {
        val event = Wire.event(JSONObject("""{"type":"completed","finishReason":"stop","usage":{"outputTokens":5},"modelId":"m","backend":"GPU"}""")) as NimbusEvent.Completed
        assertEquals(5, event.usage.outputTokens)
        assertNull(event.usage.contextUsedTokens)
    }

    @Test fun `values from a newer server do not break the client`() {
        assertNull(Wire.event(JSONObject("""{"type":"something_new"}""")))
        val event = Wire.event(JSONObject("""{"type":"completed","finishReason":"new_reason"}""")) as NimbusEvent.Completed
        assertEquals("an unknown reason is not a complete answer", FinishReason.LENGTH, event.finishReason)
        val failed = Wire.event(JSONObject("""{"type":"failed","code":"NEW_CODE","message":"m","retryable":true}""")) as NimbusEvent.Failed
        assertEquals(true, failed.error.retryable)
    }

    @Test fun `a conversation that is too long tells its exact length`() {
        val failed = Wire.event(JSONObject("""{"type":"failed","code":"CONTEXT_EXCEEDED","retryable":false,"requiredTokens":9001,"contextTokens":8192}""")) as NimbusEvent.Failed
        assertEquals(9_001, failed.error.requiredTokens)
        assertEquals(8_192, failed.error.contextTokens)
    }

    @Test fun aVectorIsLittleEndianFloat32() {
        // 1.0 and -2.5, written by hand from the contract
        assertArrayEquals(floatArrayOf(1f, -2.5f), Wire.vector(JSONObject("""{"vector":"AACAPwAAIMA="}""")), 0f)
    }

    @Test fun aRequestForVectorsHasTheFieldsOfTheContract() = assertEquals(
        """{"dimensions":256,"input":[{"content":[{"text":"a","type":"input_text"}]},{"content":[{"text":"b","type":"input_text"}]}],"priority":"background","timeout_ms":9000}""",
        JSONObject(Wire.embeddingRequest(listOf(EmbeddingInput("a"), EmbeddingInput("b")), 256, Priority.BACKGROUND, 9_000)).let { json -> json.keys().asSequence().sorted().joinToString(",", "{", "}") { "\"$it\":" + JSONObject.wrap(json[it]).let { v -> if (v is String) "\"$v\"" else v.toString() } } }
    )
}

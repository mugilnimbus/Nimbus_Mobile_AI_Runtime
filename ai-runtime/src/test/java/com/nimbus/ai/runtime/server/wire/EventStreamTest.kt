package com.nimbus.ai.runtime.server.wire

import com.nimbus.ai.api.NimbusApi
import com.nimbus.ai.runtime.server.requests.Answer
import com.nimbus.ai.runtime.server.requests.ServerFailure
import com.nimbus.ai.runtime.server.requests.TokenUsage
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** server.gate: order, one ending, and a client that reads slowly or not at all. */
class EventStreamTest {
    private val sent = mutableListOf<JSONObject>()
    private var endings = 0
    private val stream = EventStream("r1", { sent += JSONObject(it) }) { endings++ }
    private val answer = Answer(Answer.STOP, TokenUsage(10, 0, 5, 15, 8_192), "m", "GPU")
    private fun types() = sent.map { it.getString("type") }
    private fun text() = sent.filter { it.getString("type") == "text_delta" }.joinToString("") { it.getString("text") }

    @Test fun `events carry the request and a sequence without gaps`() {
        stream.started(); stream.text("a"); stream.text("b"); stream.complete(answer)
        assertEquals(listOf(1, 2, 3, 4), sent.map { it.getInt("sequence") })
        assertTrue(sent.all { it.getString("requestId") == "r1" })
    }

    @Test fun `only the first ending counts`() {
        assertTrue(stream.complete(answer))
        assertFalse(stream.cancelled())
        assertFalse(stream.fail(ServerFailure("BUSY", "x")))
        stream.expire(ServerFailure("TIMEOUT", "x"))
        stream.text("late")
        assertEquals(listOf("completed"), types())
        assertEquals(1, endings)
    }

    @Test fun `a client without acks gets no more than the window and then the whole answer`() {
        repeat(500) { stream.text("$it ") }
        stream.complete(answer)
        assertEquals(NimbusApi.EVENT_WINDOW, sent.size)
        assertEquals("the ending waits for the client", 0, endings)
        stream.ack(NimbusApi.EVENT_WINDOW)
        assertEquals((0 until 500).joinToString("") { "$it " }, text())
        assertEquals("completed", types().last())
        assertEquals(1, endings)
    }

    @Test fun `reasoning and text never mix while a client reads slowly`() {
        repeat(200) { stream.reasoning("r") }
        repeat(200) { stream.text("t") }
        stream.complete(answer)
        repeat(20) { stream.ack(sent.size) }
        assertEquals("r".repeat(200), sent.filter { it.getString("type") == "reasoning_delta" }.joinToString("") { it.getString("text") })
        assertEquals("t".repeat(200), text())
        assertEquals("completed", types().last())
    }

    @Test fun `a client that never reads gets a timeout as its only ending`() {
        repeat(500) { stream.text("x") }
        stream.complete(answer)
        stream.expire(ServerFailure("TIMEOUT", "late"))
        stream.ack(NimbusApi.EVENT_WINDOW)
        assertEquals(1, types().count { it == "completed" || it == "failed" })
        assertEquals("TIMEOUT", sent.last().getString("code"))
        assertEquals(1, endings)
    }

    @Test fun `a long text is split without breaking an emoji`() {
        val long = "a".repeat(1_999) + "\uD83D\uDE00" + "b".repeat(3_000)
        stream.text(long)
        assertEquals(long, text())
        assertTrue(sent.none { it.getString("text").last().isHighSurrogate() })
        assertTrue(sent.all { it.toString().length <= NimbusApi.MAX_EVENT_CHARACTERS })
    }

    @Test fun `a dead client ends the stream once and gets nothing more`() {
        var calls = 0
        val dead = EventStream("r2", { calls++; throw IllegalStateException("dead") }) { endings++ }
        dead.text("a"); dead.text("b"); dead.complete(answer)
        assertEquals(1, calls)
        assertEquals(1, endings)
        assertTrue(dead.isFinished)
    }

    @Test fun `an ack for an event that was not sent changes nothing`() {
        repeat(500) { stream.text("x") }
        stream.ack(9_999)
        assertEquals(NimbusApi.EVENT_WINDOW, sent.size)
    }

    @Test fun `a count that the engine did not give is left out`() {
        stream.complete(answer.copy(usage = TokenUsage(null, null, null, null, 8_192)))
        assertEquals(setOf("contextTokens", "leftOutTurns"), sent.single().getJSONObject("usage").keys().asSequence().toSet())
    }

    @Test fun `a tool call that does not fit in one event is refused`() {
        assertFalse(stream.toolCall("c", "f", "x".repeat(NimbusApi.MAX_EVENT_CHARACTERS)))
        assertTrue(sent.isEmpty())
    }

    @Test fun vectorsKeepTheirOrderAndFitInOneEvent() {
        repeat(64) { stream.embedding(it, FloatArray(768) { n -> n / 7f }) }
        stream.embedded("e", 768)
        stream.ack(64)
        assertEquals((0 until 64).toList(), sent.filter { it.getString("type") == "embedding" }.map { it.getInt("index") })
        assertTrue(sent.all { it.toString().length <= NimbusApi.MAX_EVENT_CHARACTERS })
        assertEquals("completed", types().last())
        assertEquals(1, endings)
    }
}

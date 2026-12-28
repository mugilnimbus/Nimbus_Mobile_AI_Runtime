package com.nimbus.ai.sdk.testing

import com.nimbus.ai.api.NimbusErrorCode
import com.nimbus.ai.sdk.Attachment
import com.nimbus.ai.sdk.Availability
import com.nimbus.ai.sdk.EmbeddingInput
import com.nimbus.ai.sdk.FinishReason
import com.nimbus.ai.sdk.NimbusEvent
import com.nimbus.ai.sdk.NimbusException
import com.nimbus.ai.sdk.NimbusRequest
import com.nimbus.ai.sdk.Turn
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** AC-012.2: a client can test every ending and every error code without a phone. */
class FakeNimbusClientTest {
    private val nimbus = FakeNimbusClient()
    private val request = NimbusRequest(listOf(Turn.User("Hi")))
    private fun events() = runBlocking { nimbus.respond(request).toList() }

    @Test fun `each finish reason can be produced`() {
        FinishReason.entries.forEach { reason ->
            nimbus.willAnswer("Hello", reason)
            val events = events()
            assertEquals("Hello", events.filterIsInstance<NimbusEvent.TextDelta>().joinToString("") { it.text })
            assertEquals(reason, (events.last() as NimbusEvent.Completed).finishReason)
        }
    }

    @Test fun `each error code can be produced`() {
        NimbusErrorCode.ALL.forEach { code ->
            nimbus.willFail(code, afterText = "Hel")
            val events = events()
            assertEquals(code, (events.last() as NimbusEvent.Failed).error.code)
            assertEquals(NimbusErrorCode.isRetryable(code), (events.last() as NimbusEvent.Failed).error.retryable)
        }
    }

    @Test fun `tools, reasoning, a cancel and any other order can be produced`() {
        nimbus.willCallTools("find" to "{}", "list" to "{}")
        assertEquals(listOf("call_1", "call_2"), events().filterIsInstance<NimbusEvent.ToolCall>().map { it.callId })
        nimbus.willAnswer("a", reasoning = "b")
        assertEquals("b", events().filterIsInstance<NimbusEvent.ReasoningDelta>().joinToString("") { it.text })
        nimbus.willBeCancelled()
        assertEquals(listOf(NimbusEvent.Cancelled), events())
        nimbus.willSend(NimbusEvent.Queued(1), NimbusEvent.Loading("m"), NimbusEvent.Cancelled)
        assertEquals(NimbusEvent.Queued(1), events().first())
    }

    @Test fun `an answer without one ending is refused`() {
        assertThrows(IllegalArgumentException::class.java) { nimbus.willSend(NimbusEvent.Started) }
        assertThrows(IllegalArgumentException::class.java) { nimbus.willSend(NimbusEvent.Cancelled, NimbusEvent.Started) }
    }

    @Test fun `each state of Nimbus AI gives its error`() = runBlocking {
        Availability.entries.filter { it != Availability.READY }.forEach { state ->
            nimbus.availability = state
            val code = (events().single() as NimbusEvent.Failed).error.code
            assertEquals(code, runCatching { nimbus.status() }.exceptionOrNull().let { (it as NimbusException).error.code })
            assertEquals(code, runCatching { nimbus.embed(listOf(EmbeddingInput("a"))) }.exceptionOrNull().let { (it as NimbusException).error.code })
        }
    }

    @Test fun `an answer can hang until the app stops it`() = runBlocking {
        nimbus.willHang("Hel")
        assertNull(withTimeoutOrNull(100) { nimbus.respond(request).toList() })
        nimbus.willHang("Hel")
        assertEquals(NimbusEvent.Started, nimbus.respond(request).first())
        assertEquals(2, nimbus.requests.size)
    }

    @Test fun `equal inputs have equal vectors of length one`() = runBlocking {
        val vectors = nimbus.embed(listOf("a", "a", "b").map { EmbeddingInput(it, listOf(Attachment.image(byteArrayOf(1)))) }, 128).vectors
        assertArrayEquals(vectors[0], vectors[1], 0f)
        assertTrue(vectors[0].indices.sumOf { (vectors[0][it] * vectors[2][it]).toDouble() } < 0.5)
        assertEquals(1.0, vectors[2].sumOf { (it * it).toDouble() }, 1e-3)
    }
}

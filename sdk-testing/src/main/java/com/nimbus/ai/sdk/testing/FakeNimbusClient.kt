package com.nimbus.ai.sdk.testing

import com.nimbus.ai.api.NimbusErrorCode
import com.nimbus.ai.sdk.Availability
import com.nimbus.ai.sdk.EmbeddingInput
import com.nimbus.ai.sdk.Embeddings
import com.nimbus.ai.sdk.FinishReason
import com.nimbus.ai.sdk.NimbusClient
import com.nimbus.ai.sdk.NimbusError
import com.nimbus.ai.sdk.NimbusEvent
import com.nimbus.ai.sdk.NimbusException
import com.nimbus.ai.sdk.NimbusRequest
import com.nimbus.ai.sdk.NimbusStatus
import com.nimbus.ai.sdk.Permission
import com.nimbus.ai.sdk.Priority
import com.nimbus.ai.sdk.Usage
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.math.sqrt

/**
 * Nimbus AI for the unit tests of a client app. It needs no phone. Say what the next requests get, in order, then run
 * your code and look at [requests].
 *
 * ```
 * val nimbus = FakeNimbusClient()
 * nimbus.willAnswer("Hello")
 * ```
 */
public class FakeNimbusClient : NimbusClient {
    private sealed interface Script {
        class Events(val list: List<NimbusEvent>) : Script
        class Hang(val before: List<NimbusEvent>) : Script
    }

    private val scripts = ConcurrentLinkedQueue<Script>()
    private val embeddingFailures = ConcurrentLinkedQueue<NimbusError>()
    private val sent = CopyOnWriteArrayList<NimbusRequest>()
    private val searched = CopyOnWriteArrayList<List<EmbeddingInput>>()

    /** Without [Availability.READY], each request fails with the code that belongs to it. */
    @Volatile public var availability: Availability = Availability.READY

    @Volatile public var status: NimbusStatus = NimbusStatus(
        appVersion = "2.0.0", ready = true, modelId = "gemma-4-e4b-it", modelName = "Gemma 4 E4B", loaded = true,
        inputs = setOf("text", "image", "audio"), contextTokens = 8_192, embeddings = true, granted = Permission.entries.toSet()
    )

    /** Every request that your code sent, the oldest first. */
    public val requests: List<NimbusRequest> get() = sent.toList()

    /** The inputs of every [embed] call. */
    public val embedded: List<List<EmbeddingInput>> get() = searched.toList()

    @Volatile public var isClosed: Boolean = false
        private set

    /** A complete answer, or with [FinishReason.LENGTH] one that was cut off. */
    public fun willAnswer(text: String, finishReason: FinishReason = FinishReason.STOP, reasoning: String = "", usage: Usage = Usage(100, 0, 20, 120, 8_192)): Unit =
        willSend(NimbusEvent.Started, *pieces(reasoning, NimbusEvent::ReasoningDelta), *pieces(text, NimbusEvent::TextDelta), completed(finishReason, usage))

    /** The model asks for tools. Each pair is a name and its arguments as JSON. The IDs are `call_1`, `call_2` and so on. */
    public fun willCallTools(vararg calls: Pair<String, String>): Unit =
        willSend(NimbusEvent.Started, *calls.mapIndexed { index, (name, arguments) -> NimbusEvent.ToolCall("call_${index + 1}", name, arguments) }.toTypedArray(), completed(FinishReason.TOOL_CALLS))

    /** @param code one of [NimbusErrorCode]. @param afterText what your app got before the failure. */
    public fun willFail(code: String, afterText: String = "", retryAfterMs: Long? = null, requiredTokens: Int? = null): Unit =
        willSend(*pieces(afterText, NimbusEvent::TextDelta), NimbusEvent.Failed(error(code, retryAfterMs, requiredTokens)))

    public fun willBeCancelled(afterText: String = ""): Unit = willSend(*pieces(afterText, NimbusEvent::TextDelta), NimbusEvent.Cancelled)

    /** The answer starts and never ends, until your code stops collecting it. Use it to test a Stop button. */
    public fun willHang(afterText: String = "") { scripts += Script.Hang(listOf<NimbusEvent>(NimbusEvent.Started) + pieces(afterText, NimbusEvent::TextDelta)) }

    /** Any events in any order. The last one, and only the last one, must be an ending. */
    public fun willSend(vararg events: NimbusEvent) {
        require(events.isNotEmpty() && events.indexOfFirst(::isEnding) == events.lastIndex) { "One ending must be the last event" }
        scripts += Script.Events(events.toList())
    }

    public fun willFailToEmbed(code: String) { embeddingFailures += error(code) }

    override suspend fun availability(): Availability = availability

    override suspend fun status(): NimbusStatus = problem()?.let { throw NimbusException(it) } ?: status

    override fun respond(request: NimbusRequest): Flow<NimbusEvent> = flow {
        sent += request
        problem()?.let { emit(NimbusEvent.Failed(it)); return@flow }
        when (val script = scripts.poll() ?: error("Request ${sent.size} has no answer. Call willAnswer or another will function first")) {
            is Script.Events -> script.list.forEach { emit(it) }
            is Script.Hang -> { script.before.forEach { emit(it) }; awaitCancellation() }
        }
    }

    /** Equal inputs get equal vectors, and other inputs get other ones. The vectors say nothing about the meaning. */
    override suspend fun embed(inputs: List<EmbeddingInput>, dimensions: Int, priority: Priority): Embeddings {
        searched.add(inputs)
        (problem() ?: embeddingFailures.poll())?.let { throw NimbusException(it) }
        return Embeddings(inputs.map { vector(it, dimensions) }, "fake-embeddings", dimensions)
    }

    override fun close() { isClosed = true }

    private fun problem(): NimbusError? = when (availability) {
        Availability.READY -> null
        Availability.NOT_INSTALLED -> NimbusErrorCode.NOT_INSTALLED
        Availability.UNTRUSTED_SERVER -> NimbusErrorCode.UNTRUSTED_SERVER
        Availability.UPDATE_REQUIRED -> NimbusErrorCode.API_NOT_SUPPORTED
        Availability.CANNOT_START -> NimbusErrorCode.CANNOT_START
        Availability.ACCESS_REQUIRED -> NimbusErrorCode.ACCESS_REQUIRED
    }?.let { error(it) }

    private fun error(code: String, retryAfterMs: Long? = null, requiredTokens: Int? = null) =
        NimbusError(code, "Set by the test", NimbusErrorCode.isRetryable(code), retryAfterMs, requiredTokens, requiredTokens?.let { status.contextTokens })

    private fun completed(reason: FinishReason, usage: Usage = Usage(100, 0, 20, 120, 8_192)) = NimbusEvent.Completed(reason, usage, "gemma-4-e4b-it", "GPU")
    private fun isEnding(event: NimbusEvent) = event is NimbusEvent.Completed || event is NimbusEvent.Failed || event is NimbusEvent.Cancelled

    /** Two pieces, because an app must join them. */
    private fun pieces(text: String, event: (String) -> NimbusEvent): Array<NimbusEvent> =
        if (text.isEmpty()) emptyArray() else text.chunked((text.length + 1) / 2).map(event).toTypedArray()

    private fun vector(input: EmbeddingInput, dimensions: Int): FloatArray {
        val random = java.util.Random(input.hashCode().toLong())
        val numbers = FloatArray(dimensions) { random.nextGaussian().toFloat() }
        val length = sqrt(numbers.sumOf { (it * it).toDouble() }).toFloat()
        return FloatArray(dimensions) { numbers[it] / length }
    }
}

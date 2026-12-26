package com.nimbus.ai.runtime.server.queue

import com.nimbus.ai.api.NimbusErrorCode
import com.nimbus.ai.runtime.server.ServerFailure
import com.nimbus.ai.runtime.server.ServerRequest
import com.nimbus.ai.runtime.server.engine.AnswerEngine
import com.nimbus.ai.runtime.server.engine.AnswerOutput
import com.nimbus.ai.runtime.server.gate.EventStream

/** Each lane runs one request at a time. Embeddings use the CPU, so a search does not wait for an answer on the GPU. */
internal enum class Lane { ANSWERS, EMBEDDINGS }

/** What a request does when its turn comes. */
internal interface Work {
    /** True if no person waits for the result. */
    val background: Boolean
    val timeoutMs: Long
    /** Does the work and gives [events] its ending, or throws a ServerFailure. */
    suspend fun run(events: EventStream)
    /** Stops [run] soon. Safe from any thread. */
    fun stop()
}

internal class AnswerWork(private val engine: AnswerEngine, private val request: ServerRequest) : Work {
    override val background get() = request.background
    override val timeoutMs get() = request.timeoutMs
    override fun stop() = engine.stop(request)

    override suspend fun run(events: EventStream) {
        val answer = engine.answer(request, object : AnswerOutput {
            override val wanted get() = !events.isFinished
            override fun loading(modelName: String) = events.loading(modelName)
            override fun started() = events.started()
            override fun text(value: String) = events.text(value)
            override fun reasoning(value: String) = events.reasoning(value)
            override fun toolCall(callId: String, name: String, arguments: String) {
                if (!events.toolCall(callId, name, arguments)) throw ServerFailure(NimbusErrorCode.ENGINE_FAILED, "A tool call is too large for one event")
            }
        })
        events.complete(answer)
    }
}

package com.nimbus.ai.runtime.server.engine

import com.nimbus.ai.api.NimbusErrorCode
import com.nimbus.ai.runtime.server.queue.Work
import com.nimbus.ai.runtime.server.requests.Answer
import com.nimbus.ai.runtime.server.requests.ServerFailure
import com.nimbus.ai.runtime.server.requests.ServerRequest
import com.nimbus.ai.runtime.server.wire.EventStream

/** Writes the answers. It knows no apps and no access. */
internal interface AnswerEngine {
    /** Writes one answer. Throws a ServerFailure if it cannot. The queue calls it for one request at a time. */
    suspend fun answer(request: ServerRequest, output: AnswerOutput): Answer

    /** Stops the answer to [request] soon. Safe from any thread, and without effect if another request runs. */
    fun stop(request: ServerRequest)
}

internal interface AnswerOutput {
    /** False after the request ended. The engine then skips the rest of its work. */
    val wanted: Boolean
    fun loading(modelName: String)
    fun started()
    fun text(value: String)
    fun reasoning(value: String)
    fun toolCall(callId: String, name: String, arguments: String)
}

/** One answer, as the queue runs it. */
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

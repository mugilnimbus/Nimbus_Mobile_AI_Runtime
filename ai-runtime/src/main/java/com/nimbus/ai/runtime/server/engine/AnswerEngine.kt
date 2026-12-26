package com.nimbus.ai.runtime.server.engine

import com.nimbus.ai.runtime.server.Answer
import com.nimbus.ai.runtime.server.ServerRequest

/** What the queue needs from the model side. It knows no apps and no access. */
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

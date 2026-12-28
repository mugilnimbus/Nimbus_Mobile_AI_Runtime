package com.nimbus.ai.runtime.server.queue

import com.nimbus.ai.runtime.server.wire.EventStream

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

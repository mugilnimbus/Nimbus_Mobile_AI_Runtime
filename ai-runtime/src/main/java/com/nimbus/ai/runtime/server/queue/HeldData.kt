package com.nimbus.ai.runtime.server.queue

import com.nimbus.ai.api.NimbusErrorCode
import com.nimbus.ai.runtime.server.requests.ServerFailure

/** The memory of all requests that wait or run, so many large ones cannot end the server. */
internal class HeldData(private val limit: Long = LIMIT_BYTES) {
    private var held = 0L

    @Synchronized fun take(bytes: Long) {
        if (held + bytes > limit) throw ServerFailure(NimbusErrorCode.BUSY, "The waiting requests hold too much data. Try again soon", retryAfterMs = RequestQueue.BUSY_RETRY_MS)
        held += bytes
    }

    @Synchronized fun give(bytes: Long) { held -= bytes }

    companion object { const val LIMIT_BYTES = 64_000_000L }
}

package com.nimbus.ai.runtime.server.queue

import com.nimbus.ai.runtime.server.requests.ServerFailure
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class HeldDataTest {
    @Test fun `too much data is refused until some leaves`() {
        val held = HeldData(100)
        held.take(60)
        assertEquals("BUSY", assertThrows(ServerFailure::class.java) { held.take(41) }.code)
        held.take(40)
        held.give(60)
        held.take(60)
    }
}

package com.nimbus.ai.runtime.server.lifecycle

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** A loaded model stays loaded when the person leaves Nimbus AI; only memory pressure unloads it. */
class TrimMemoryTest {
    @Test
    fun leavingTheScreenKeepsTheModel() {
        assertFalse(trimReleasesEngine(20)) // TRIM_MEMORY_UI_HIDDEN
        assertFalse(trimReleasesEngine(40)) // TRIM_MEMORY_BACKGROUND
        assertFalse(trimReleasesEngine(5)) // TRIM_MEMORY_RUNNING_MODERATE
    }

    @Test
    fun memoryPressureUnloadsIt() {
        assertTrue(trimReleasesEngine(10)) // TRIM_MEMORY_RUNNING_LOW
        assertTrue(trimReleasesEngine(15)) // TRIM_MEMORY_RUNNING_CRITICAL
        assertTrue(trimReleasesEngine(60)) // TRIM_MEMORY_MODERATE
        assertTrue(trimReleasesEngine(80)) // TRIM_MEMORY_COMPLETE
    }
}

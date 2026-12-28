package com.nimbus.ai.runtime.server.access

import android.app.ApplicationExitInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** server.gate.records.marks: an app whose requests crash the engine twice waits, and no other app does. */
class CrashMarksTest {
    private val minute = 60_000L
    private fun after(vararg crashes: Triple<String, String, Long>) =
        crashes.fold(emptyList<Crash>()) { known, (app, request, at) -> withCrash(known, Crash(app, request, at), at) }

    @Test fun twoCrashesInTenMinutesPauseOnlyThatApp() {
        val crashes = after(Triple("a", "1", 0L), Triple("b", "2", minute), Triple("a", "3", 9 * minute))
        assertEquals(10 * minute, pauseLeft(crashes, "a", 9 * minute))
        assertEquals(minute, pauseLeft(crashes, "a", 18 * minute))
        assertEquals("the pause ends", 0L, pauseLeft(crashes, "a", 19 * minute))
        assertEquals(0L, pauseLeft(crashes, "b", 9 * minute))
    }

    @Test fun oneCrashOrTwoFarApartPauseNothing() {
        assertEquals(0L, pauseLeft(after(Triple("a", "1", 0L)), "a", 1))
        assertEquals(0L, pauseLeft(after(Triple("a", "1", 0L), Triple("a", "2", 11 * minute)), "a", 11 * minute))
    }

    @Test fun theRepeatOfTheSdkCountsOnceButNotForEver() {
        val repeated = after(Triple("a", "1", 0L), Triple("a", "1", 5_000L))
        assertEquals(0L, pauseLeft(repeated, "a", 5_000))
        val third = withCrash(repeated, Crash("a", "1", 9_000), 9_000)
        assertTrue("an app cannot hide behind one ID", pauseLeft(third, "a", 9_000) > 0)
    }

    @Test fun aClockThatWentBackDoesNotPauseAnApp() {
        val crashes = after(Triple("a", "1", 100 * minute), Triple("a", "2", 101 * minute))
        assertEquals(0L, pauseLeft(crashes, "a", minute))
    }

    @Test fun onlyAFaultInNativeCodeCounts() {
        assertTrue(isNativeCrash(ApplicationExitInfo.REASON_CRASH_NATIVE, 6))
        assertTrue(isNativeCrash(ApplicationExitInfo.REASON_SIGNALED, 11))
        assertFalse("killed by Android", isNativeCrash(ApplicationExitInfo.REASON_SIGNALED, 9))
        assertFalse(isNativeCrash(ApplicationExitInfo.REASON_LOW_MEMORY, 0))
        assertFalse(isNativeCrash(ApplicationExitInfo.REASON_USER_REQUESTED, 0))
    }
}

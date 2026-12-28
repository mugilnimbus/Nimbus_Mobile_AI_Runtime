package com.nimbus.ai.runtime.server.gpu

import android.app.ApplicationExitInfo
import com.nimbus.ai.runtime.models.RuntimeBackend
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Only a crash turns the GPU off; a process that Android closed says nothing about it. */
class BackendCrashGuardTest {
    @Test
    fun aProcessThatAndroidClosedKeepsTheBackend() {
        assertFalse(exitBlamesBackend(ApplicationExitInfo.REASON_OTHER, 0, "umms_selfcheck"))
        assertFalse(exitBlamesBackend(ApplicationExitInfo.REASON_LOW_MEMORY, 0, null))
        assertFalse(exitBlamesBackend(ApplicationExitInfo.REASON_USER_REQUESTED, 0, "stop com.nimbus.ai.runtime due to from process:28493"))
        assertFalse(exitBlamesBackend(ApplicationExitInfo.REASON_PACKAGE_UPDATED, 0, "stop com.nimbus.ai.runtime due to killDueToPackageUpdate"))
        assertFalse(exitBlamesBackend(ApplicationExitInfo.REASON_SIGNALED, 9, null))
    }

    @Test
    fun aCrashTurnsItOff() {
        assertTrue(exitBlamesBackend(ApplicationExitInfo.REASON_CRASH_NATIVE, 6, "crash"))
        assertTrue(exitBlamesBackend(ApplicationExitInfo.REASON_CRASH, 0, "crash"))
        assertTrue(exitBlamesBackend(ApplicationExitInfo.REASON_SIGNALED, 11, null))
    }

    @Test
    fun aStopForTooManyBuffersTurnsItOff() {
        assertTrue(exitBlamesBackend(ApplicationExitInfo.REASON_USER_REQUESTED, 0, "stop com.nimbus.ai.runtime due to used too many dmabuf resource,dmabuf used rss:3595344kb,dmabuf threshold:1572864kb"))
    }

    @Test
    fun aGpuCrashOnThisPhoneKeepsAutoOnTheCpu() {
        val auto = listOf(RuntimeBackend.GPU, RuntimeBackend.CPU)
        assertTrue(gpuAllowedOrder(auto, gpuCrashed = false) == auto)
        assertTrue(gpuAllowedOrder(auto, gpuCrashed = true) == listOf(RuntimeBackend.CPU))
    }
}

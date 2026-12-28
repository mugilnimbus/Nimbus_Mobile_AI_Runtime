package com.nimbus.ai.runtime.server.lifecycle

import com.nimbus.ai.runtime.control.ServerSettings
import com.nimbus.ai.runtime.models.InstalledModel
import com.nimbus.ai.runtime.models.ModelCapability
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** When a loaded model leaves memory, and when a load is refused. */
class EngineLifeTest {
    private val minute = 60_000L

    @Test
    fun anIdleModelLeavesAfterFiveMinutesByDefault() {
        val limit = ServerSettings().idleMinutes
        assertEquals(5, limit)
        assertNull(idleUnloadReason(5 * minute - 1, limit, shortOfMemory = false))
        assertNotNull(idleUnloadReason(5 * minute, limit, shortOfMemory = false))
    }

    @Test
    fun aModelLeavesOneMinuteAfterTheLastAppDisconnects() {
        assertNull(idleUnloadReason(2 * minute, 5, false, appsGoneMilliseconds = minute - 1))
        assertNotNull(idleUnloadReason(2 * minute, 5, false, appsGoneMilliseconds = minute))
        assertNull("a request that ended after the app left keeps it", idleUnloadReason(minute - 1, 5, false, appsGoneMilliseconds = 3 * minute))
    }

    @Test
    fun aModelThatThePersonLoadedWaitsForTheIdleTime() {
        assertNull(idleUnloadReason(4 * minute, 5, false, appsGoneMilliseconds = null))
    }

    @Test
    fun neverUnloadStillGivesWayWhenThePhoneIsShortOfMemory() {
        assertNull(idleUnloadReason(600 * minute, 0, false, appsGoneMilliseconds = 600 * minute))
        assertNotNull(idleUnloadReason(0, 0, shortOfMemory = true))
    }

    @Test
    fun anIdleModelGivesWayWhenAnotherAppTakesOneGigabyte() {
        val most = 3_300_000_000L
        assertFalse("small changes keep the model", phoneNeedsMemory(most - 900_000_000L, most, lowMemoryFlag = false))
        assertTrue(phoneNeedsMemory(most - 1_000_000_000L, most, lowMemoryFlag = false))
        assertTrue(phoneNeedsMemory(most, most, lowMemoryFlag = true))
        assertFalse("more free memory is never a reason", phoneNeedsMemory(most, 0, lowMemoryFlag = false))
    }

    @Test
    fun aLoadNeedsTheMeasuredMemory() {
        val need = memoryNeed(model("gemma-4-e2b-it"), 8_192)
        assertFalse(memoryAllowsLoad(need - 1, shortOfMemory = false, neededBytes = need))
        assertTrue(memoryAllowsLoad(need, shortOfMemory = false, neededBytes = need))
        assertFalse(memoryAllowsLoad(Long.MAX_VALUE, shortOfMemory = true, neededBytes = need))
    }

    @Test
    fun e4bIsRefusedWithMemoryThatIsEnoughForE2b() {
        val free = 4_000_000_000L
        assertTrue(memoryAllowsLoad(free, shortOfMemory = false, neededBytes = memoryNeed(model("gemma-4-e2b-it"), 8_192)))
        assertFalse(memoryAllowsLoad(free, shortOfMemory = false, neededBytes = memoryNeed(model("gemma-4-e4b-it"), 8_192)))
    }

    @Test
    fun aLargerContextNeedsMore() {
        val e4b = model("gemma-4-e4b-it")
        assertTrue(memoryNeed(e4b, 16_384) > memoryNeed(e4b, 8_192))
        assertTrue(memoryNeed(e4b, 8_192) > memoryNeed(e4b, 4_096))
    }

    @Test
    fun theSearchModelIsRefusedOnlyWhenAndroidIsShortOfMemory() {
        val need = memoryNeed(model("embeddinggemma-2-740m").copy(capabilities = setOf(ModelCapability.EMBEDDING)), 2_048)
        assertTrue(memoryAllowsLoad(1, shortOfMemory = false, neededBytes = need))
        assertFalse(memoryAllowsLoad(Long.MAX_VALUE, shortOfMemory = true, neededBytes = need))
    }

    @Test
    fun anImportedModelIsJudgedByItsSize() = assertEquals(1_600_000_000L, memoryNeed(model("import-1", 1_000_000_000L), 4_096))

    private fun model(id: String, bytes: Long = 1) = InstalledModel(id, id, "$id.litertlm", bytes, "", setOf(ModelCapability.TEXT), 32_768, "", "")

    @Test
    fun onlyASevereThermalStateRefusesRequests() {
        assertNull(thermalRefusal(android.os.PowerManager.THERMAL_STATUS_MODERATE))
        assertEquals("TOO_HOT", thermalRefusal(android.os.PowerManager.THERMAL_STATUS_SEVERE)?.code)
    }
}

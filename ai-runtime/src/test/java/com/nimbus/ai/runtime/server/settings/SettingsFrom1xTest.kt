package com.nimbus.ai.runtime.server.settings

import com.nimbus.ai.runtime.control.ServerSettings
import com.nimbus.ai.runtime.models.RuntimeBackend
import org.junit.Assert.assertEquals
import org.junit.Test

/** An update from 1.x keeps what the person chose. */
class SettingsFrom1xTest {
    private fun from(vararg old: Pair<String, Any?>) = settingsFrom1x(mapOf(*old))

    @Test
    fun aNewInstallGetsTheDefaults() = assertEquals(ServerSettings(8_192, 5, RuntimeBackend.AUTO, true), settingsFrom1x(emptyMap()))

    @Test
    fun choicesStay() {
        val settings = from("context" to 16_384, "context_default_version" to 1, "idle_unload_minutes" to 0, "idle_default_version" to 1, "backend" to "CPU", "mtp" to false, "system_prompt" to "Be brief")
        assertEquals(ServerSettings(16_384, 0, RuntimeBackend.CPU, mtp = false, tryItInstructions = "Be brief"), settings)
    }

    @Test
    fun theContextIsRaisedToTheNextChoice() {
        assertEquals(4_096, from("context" to 512).contextTokens)
        assertEquals(8_192, from("context" to 4_097).contextTokens)
    }

    @Test
    fun oldDefaultsBecomeTheNewOnes() {
        assertEquals(8_192, from("context" to 16_384).contextTokens)
        assertEquals(5, from("idle_unload_minutes" to 10).idleMinutes)
        assertEquals("10 chosen in 1.3 is a real choice", 10, from("idle_unload_minutes" to 10, "idle_default_version" to 1).idleMinutes)
    }

    @Test
    fun aModelThatWasNotKeptLoadedLeavesAfterAMinute() = assertEquals(1, from("keep_warm" to false, "idle_unload_minutes" to 0).idleMinutes)

    @Test
    fun aDamagedFileGivesDefaultsAndNoCrash() = assertEquals(ServerSettings(), from("context" to "x", "backend" to 3, "mtp" to "yes", "system_prompt" to 1))
}

package com.nimbus.ai.runtime

import com.nimbus.ai.contract.InferenceProtocol
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SessionProtocolTest {
    @Test
    fun `user content is transported without a runtime-owned prompt wrapper`() {
        assertEquals("What did I spend?", modelContentFor(InferenceProtocol.ROLE_USER, "What did I spend?", null))
    }

    @Test
    fun `tool results retain their call identity for the native conversation`() {
        assertEquals(
            "<tool_result tool_call_id=\"call-7\">\n{\"totalMinor\":4200}\n</tool_result>",
            modelContentFor(InferenceProtocol.ROLE_TOOL, "{\"totalMinor\":4200}", "call-7")
        )
    }

    @Test
    fun `tool result without identity is rejected`() {
        val error = runCatching { modelContentFor(InferenceProtocol.ROLE_TOOL, "{}", null) }.exceptionOrNull()
        assertEquals("INVALID_MESSAGE", (error as RuntimeSessionException).code)
    }

    @Test
    fun `context projection reserves the full possible response before generation`() {
        assertTrue(sessionContextHasCapacity(100, 400, 100, 300))
        assertFalse(sessionContextHasCapacity(101, 400, 100, 300))
    }

    @Test
    fun `client session context also bounds the native engine cache`() {
        val configured = runtimeSettingsForSession(
            defaults = RuntimeSettings(contextTokens = 8192, maxOutputTokens = 2048),
            contextLimit = 4096,
            maxOutputTokens = 1024,
            temperature = 0.2,
            topK = 20,
            topP = 0.9,
            seed = 7,
            systemPrompt = "Application-owned prompt"
        )

        assertEquals(4096, configured.contextTokens)
        assertEquals(1024, configured.maxOutputTokens)
        assertEquals("Application-owned prompt", configured.systemPrompt)
    }

    @Test
    fun `session context cannot exceed either runtime or model profile`() {
        assertEquals(2048, boundedSessionContext(requested = 4096, runtimeDefault = 8192, modelMaximum = 2048))
        assertEquals(8192, boundedSessionContext(requested = 8192, runtimeDefault = 4096, modelMaximum = 32768))
        assertEquals(1024, boundedSessionContext(requested = 1024, runtimeDefault = 8192, modelMaximum = 4096))
        assertEquals(4096, boundedSessionContext(requested = 0, runtimeDefault = 4096, modelMaximum = 32768))
    }

    @Test
    fun `context compaction retains the latest role bounded exchange`() {
        val history = listOf(
            RuntimeHistoryMessage(InferenceProtocol.ROLE_USER, "old user"),
            RuntimeHistoryMessage(RUNTIME_HISTORY_MODEL_ROLE, "old model"),
            RuntimeHistoryMessage(InferenceProtocol.ROLE_TOOL, "latest tool"),
            RuntimeHistoryMessage(RUNTIME_HISTORY_MODEL_ROLE, "latest model")
        )

        assertEquals(history.takeLast(2), compactedRuntimeHistory(history))
    }

    @Test
    fun `a full session can admit a user turn after compaction`() {
        val history = listOf(
            RuntimeHistoryMessage(InferenceProtocol.ROLE_USER, "u".repeat(4_000)),
            RuntimeHistoryMessage(RUNTIME_HISTORY_MODEL_ROLE, "m".repeat(4_000)),
            RuntimeHistoryMessage(InferenceProtocol.ROLE_USER, "short"),
            RuntimeHistoryMessage(RUNTIME_HISTORY_MODEL_ROLE, "answer")
        )
        val full = estimatedTokenCount(400 + history.sumOf { it.content.length })
        assertFalse(sessionContextHasCapacity(full, 100, 384, 2_048))
        val compacted = compactedContextTokens(400, history, keepMessages = 2)
        assertEquals(estimatedTokenCount(400 + "short".length + "answer".length), compacted)
        assertTrue(sessionContextHasCapacity(compacted, 100, 384, 2_048))
    }

    @Test
    fun anAppReclaimsItsOldestIdleSessionButNeverABusyOne() {
        assertEquals("a", oldestIdleSession(listOf("a" to true, "b" to true)))
        assertEquals("b", oldestIdleSession(listOf("a" to false, "b" to true)))
        assertEquals(null, oldestIdleSession(listOf("a" to false, "b" to false)))
    }

    @Test
    fun oneEngineWidensForEveryOpenSessionInsteadOfRefusing() {
        val text = EngineProfile(setOf(ModelCapability.TEXT), 4_096, 4, mtp = true)
        val vision = EngineProfile(setOf(ModelCapability.TEXT, ModelCapability.VISION), 8_192, 2, mtp = false)
        // A second app with vision and a larger context widens the loaded text engine.
        val widened = sharedEngineProfile(requesting = vision, others = listOf(text), loaded = text)
        assertEquals(setOf(ModelCapability.TEXT, ModelCapability.VISION), widened.capabilities)
        assertEquals(8_192, widened.contextTokens)
        assertEquals(4, widened.maxImages)
        assertTrue("MTP stays as loaded while others are open", widened.mtp)
        // The text app's next message fits the widened engine, so nothing reloads.
        assertTrue(sharedEngineProfile(requesting = text, others = listOf(vision), loaded = widened) === widened)
        // Alone, a session gets exactly its own profile.
        assertEquals(vision, sharedEngineProfile(requesting = vision, others = emptyList(), loaded = null))
    }

    @Test
    fun onlyASevereThermalStateRefusesRequests() {
        assertEquals(null, thermalRefusal(android.os.PowerManager.THERMAL_STATUS_MODERATE))
        assertEquals("TOO_HOT", thermalRefusal(android.os.PowerManager.THERMAL_STATUS_SEVERE)?.code)
    }
}

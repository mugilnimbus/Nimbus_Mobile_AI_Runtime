package com.nimbus.ai.runtime

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Each NPU engine has its own limit; the GPU and CPU get the setting (8K by default). */
class NpuContextTest {
    @Test
    fun theDefaultContextIs8K() {
        assertEquals(8_192, RuntimeSettings().contextTokens)
    }

    @Test
    fun aChatOnTheNpuGetsTheNpuContext() {
        assertEquals(8_192, servingContextTokens(16_384, NIMBUS_NPU_CONTEXT_TOKENS))
        assertEquals(4_096, servingContextTokens(16_384, GENIEX_NPU_CONTEXT_TOKENS))
        assertEquals(16_384, servingContextTokens(16_384, npuContext = null))
    }

    @Test
    fun aSmallerSettingStaysOnTheNpu() {
        assertEquals(2_048, servingContextTokens(2_048, NIMBUS_NPU_CONTEXT_TOKENS))
    }

    @Test
    fun aChatThatOutgrewTheNpuContextDoesNotFitIt() {
        assertTrue(sessionContextHasCapacity(6_000, 200, 384, NIMBUS_NPU_CONTEXT_TOKENS))
        assertFalse(sessionContextHasCapacity(6_000, 200, 384, GENIEX_NPU_CONTEXT_TOKENS))
    }
}

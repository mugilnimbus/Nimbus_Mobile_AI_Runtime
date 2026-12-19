package com.nimbus.ai.runtime

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NpuBackendTest {
    private fun npu(
        choice: RuntimeBackend = RuntimeBackend.AUTO,
        pack: Boolean = true,
        crashed: Boolean = false,
        media: Boolean = false,
        schema: Boolean = true
    ) = runsOnNpu(choice, pack, crashed, media, schema)

    @Test
    fun autoAndNpuRunTextOnTheNpuWhenThePackIsInstalled() {
        assertTrue(npu(RuntimeBackend.AUTO))
        assertTrue(npu(RuntimeBackend.NPU))
    }

    @Test
    fun gpuAndCpuChoicesNeverUseTheNpu() {
        assertFalse(npu(RuntimeBackend.GPU))
        assertFalse(npu(RuntimeBackend.CPU))
    }

    @Test
    fun eachMissingConditionKeepsTheRequestOnLiteRt() {
        assertFalse(npu(pack = false))
        assertFalse(npu(crashed = true))
        assertFalse(npu(media = true))
        assertFalse(npu(schema = false))
    }

    @Test
    fun npuChoiceStillHasALiteRtFallbackOrder() {
        assertEquals(listOf(RuntimeBackend.GPU, RuntimeBackend.CPU), runtimeBackendOrder(RuntimeBackend.NPU, setOf(ModelCapability.TEXT)))
    }

    @Test
    fun npuPackIsPinnedAndAcceleratesGemma4E2B() {
        val pack = publicModels.single { it.isNpuPack }
        assertEquals("gemma-4-e2b-it", pack.accelerates)
        assertTrue(publicModels.any { it.id == pack.accelerates && !it.isNpuPack })
        assertEquals(".gguf", pack.fileExtension)
        assertTrue(pack.url.contains("/resolve/2a8538c2e2d4687953a86c422c7c623cfd022880/"))
        assertEquals("8e30dff3ac4c8434c49a7036fa15564bdbb6044e42bf04550bf1a096ad7e6a52", pack.sha256)
        val draft = assertNotNull(pack.companion).let { pack.companion!! }
        assertTrue(draft.url.startsWith("https://") && draft.url.contains("/resolve/2a8538c2e2d4687953a86c422c7c623cfd022880/"))
        assertEquals(64, draft.sha256.length)
        assertTrue(pack.expectedBytes < RuntimeModelStore.MAX_MODEL_BYTES)
    }

    @Test
    fun npuChatKeepsRolesAndOrder() {
        val messages = npuChatMessages(
            "system text",
            listOf(RuntimeHistoryMessage("user", "hi"), RuntimeHistoryMessage(RUNTIME_HISTORY_MODEL_ROLE, "hello")),
            "next"
        )
        assertEquals(listOf("system", "user", "assistant", "user"), messages.map { it.role })
        assertEquals(listOf("system text", "hi", "hello", "next"), messages.map { it.content })
    }
}

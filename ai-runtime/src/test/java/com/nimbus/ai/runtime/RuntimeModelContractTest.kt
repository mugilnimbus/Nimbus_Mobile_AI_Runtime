package com.nimbus.ai.runtime

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RuntimeModelContractTest {
    @Test
    fun `runtime accepts only LiteRT-LM bundles`() {
        assertTrue(isCompatibleRuntimeModelName("Qwen3.litertlm"))
        assertTrue(isCompatibleRuntimeModelName("MODEL.LITERTLM"))
        assertFalse(isCompatibleRuntimeModelName("legacy.task"))
        assertFalse(isCompatibleRuntimeModelName("model.gguf"))
    }

    @Test
    fun `curated models are secure and explicitly licensed`() {
        assertTrue(publicModels.isNotEmpty())
        publicModels.forEach { model ->
            assertTrue(model.url.startsWith("https://"))
            assertTrue(model.license.isNotBlank())
            assertTrue(model.url.contains(model.fileExtension))
        }
    }

    @Test
    fun `curated model identifiers are unique`() {
        assertEquals(publicModels.size, publicModels.map { it.id }.distinct().size)
    }

    @Test
    fun `curated catalog contains the two verified Gemma chat models`() {
        assertEquals(setOf("gemma-4-e2b-it", "gemma-4-e4b-it"), publicModels.filter { ModelCapability.TEXT in it.capabilities }.map { it.id }.toSet())
        val e4b = publicModels.single { it.id == "gemma-4-e4b-it" }
        assertEquals(3_486_040_064L, e4b.expectedBytes)
        assertTrue(e4b.expectedBytes < RuntimeModelStore.MAX_MODEL_BYTES)
        assertEquals("5fe10535721076d52470ace26f54952b1648fbbaf5e56f707e5432a74dc5bd1d", e4b.sha256)
        assertTrue(e4b.url.contains("/resolve/80a37bb066c198b9464c839124b8541c33d5463f/"))
        val gemma = publicModels.single { it.id == "gemma-4-e2b-it" }
        assertTrue(gemma.expectedBytes in 2_000_000_000L..3_000_000_000L)
        assertTrue(gemma.capabilities.containsAll(setOf(ModelCapability.TEXT, ModelCapability.VISION, ModelCapability.AUDIO)))
        assertEquals(2_588_147_712L, gemma.expectedBytes)
        assertEquals("181938105e0eefd105961417e8da75903eacda102c4fce9ce90f50b97139a63c", gemma.sha256)
        assertTrue(gemma.url.contains("/resolve/6b78abd019e61a1ca4cbe3b212d2c9ce8ff38a94/"))
    }

    @Test
    fun `the catalog offers no NPU pack`() {
        assertTrue(publicModels.none { "npu" in it.id.lowercase() || "npu" in it.title.lowercase() })
        assertTrue(publicModels.all { it.fileExtension == ".litertlm" })
    }

    @Test
    fun `library bounds cover requested three gigabyte class without unbounded files`() {
        assertTrue(RuntimeModelStore.MAX_MODEL_BYTES >= 3L * 1024L * 1024L * 1024L)
        assertTrue(RuntimeModelStore.MAX_MODEL_BYTES <= 4L * 1024L * 1024L * 1024L)
        assertTrue(RuntimeModelStore.STORAGE_RESERVE_BYTES >= 512L * 1024L * 1024L)
    }

    @Test
    fun `auto backend tries gpu first and falls back to cpu`() {
        assertEquals(
            listOf(RuntimeBackend.GPU, RuntimeBackend.CPU),
            runtimeBackendOrder(RuntimeBackend.AUTO, setOf(ModelCapability.TEXT))
        )
        assertEquals(
            listOf(RuntimeBackend.GPU, RuntimeBackend.CPU),
            runtimeBackendOrder(RuntimeBackend.AUTO, setOf(ModelCapability.TEXT, ModelCapability.VISION))
        )
    }

    @Test
    fun `explicit backend choices remain explicit`() {
        assertEquals(listOf(RuntimeBackend.GPU), runtimeBackendOrder(RuntimeBackend.GPU, setOf(ModelCapability.TEXT)))
        assertEquals(listOf(RuntimeBackend.CPU), runtimeBackendOrder(RuntimeBackend.CPU, setOf(ModelCapability.VISION)))
    }

    @Test
    fun `safe token estimate never calls native session metrics`() {
        assertEquals(0, estimatedTokenCount(0))
        assertEquals(1, estimatedTokenCount(1))
        assertEquals(2, estimatedTokenCount(8))
    }

    @Test
    fun `recent model writes receive a bounded finalization retry`() {
        assertTrue(shouldRetryModelVerification(nowMillis = 200_000L, lastModifiedMillis = 150_000L, graceMillis = 120_000L))
        assertFalse(shouldRetryModelVerification(nowMillis = 300_000L, lastModifiedMillis = 150_000L, graceMillis = 120_000L))
        assertFalse(shouldRetryModelVerification(nowMillis = 100_000L, lastModifiedMillis = 150_000L, graceMillis = 120_000L))
    }

    @Test
    fun `a gpu crash on this phone keeps auto on cpu`() {
        val auto = listOf(RuntimeBackend.GPU, RuntimeBackend.CPU)
        assertEquals(auto, gpuAllowedOrder(auto, gpuCrashed = false))
        assertEquals(listOf(RuntimeBackend.CPU), gpuAllowedOrder(auto, gpuCrashed = true))
    }
}

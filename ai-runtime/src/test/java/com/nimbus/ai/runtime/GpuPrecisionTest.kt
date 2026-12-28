package com.nimbus.ai.runtime

import com.nimbus.ai.runtime.models.gpuNeedsFullPrecision
import com.nimbus.ai.runtime.models.publicModels
import org.junit.Assert.assertEquals
import org.junit.Test

/** `spikes/gpu-recall`: E2B misreads long chats with 16-bit numbers on the GPU; E4B does not. */
class GpuPrecisionTest {
    @Test
    fun onlyE2bGetsFullPrecisionOnTheGpu() {
        val full = publicModels.filter { gpuNeedsFullPrecision(it.id) }.map { it.id }
        assertEquals(listOf("gemma-4-e2b-it"), full)
    }
}

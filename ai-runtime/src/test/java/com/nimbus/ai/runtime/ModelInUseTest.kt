package com.nimbus.ai.runtime

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ModelInUseTest {
    private val all = setOf(ModelCapability.TEXT, ModelCapability.VISION, ModelCapability.AUDIO)
    private fun model(id: String, name: String, capabilities: Set<ModelCapability> = all, accelerates: String? = null) =
        InstalledModel(id, name, "$id.litertlm", 1L, "0", capabilities, 4_096, "Apache-2.0", "test", accelerates)

    private val e2b = model("gemma-4-e2b-it", "Gemma 4 E2B")
    private val e4b = model("gemma-4-e4b-it", "Gemma 4 E4B")
    private val pack = model("gemma-4-e2b-it-npu", "Gemma 4 E2B · NPU pack", setOf(ModelCapability.TEXT), accelerates = e2b.id)
    private val textOnly = model("imported", "Imported", setOf(ModelCapability.TEXT))
    private val embedding = model("embeddinggemma", "EmbeddingGemma", setOf(ModelCapability.EMBEDDING))
    private val installed = listOf(e2b, pack, e4b, textOnly, embedding)

    @Test fun loadedModelAnswersEvenWhenAnotherIsTheDefault() {
        assertEquals(e4b, servingModel(loadedId = e4b.id, default = e2b, installed = installed))
    }

    @Test fun defaultModelAnswersWhenNothingIsLoaded() {
        assertEquals(e2b, servingModel(loadedId = null, default = e2b, installed = installed))
    }

    @Test fun anNpuPackOrEmbeddingModelNeverAnswersChat() {
        assertEquals(e2b, servingModel(loadedId = pack.id, default = e2b, installed = installed))
        assertEquals(e2b, servingModel(loadedId = embedding.id, default = e2b, installed = installed))
    }

    @Test fun aRemovedDefaultAnswersNothing() {
        assertNull(servingModel(loadedId = null, default = e4b, installed = listOf(e2b)))
    }

    @Test fun noModelWhenNothingIsInstalled() {
        assertNull(servingModel(loadedId = null, default = null, installed = emptyList()))
    }

    @Test fun modelInUseAndItsPackComeFirst() {
        assertEquals(listOf(e2b, pack, e4b, textOnly, embedding), modelListOrder(installed, e2b.id))
        assertEquals(listOf(e4b, e2b, textOnly, pack, embedding), modelListOrder(installed, e4b.id))
    }

    @Test fun packIsInUseOnlyWithItsOwnModelAndAnNpuSetting() {
        assertNull(npuPackIdleReason(pack, e2b, RuntimeBackend.AUTO))
        assertNull(npuPackIdleReason(pack, e2b, RuntimeBackend.NPU))
        assertEquals("Gemma 4 E4B is in use, and this pack runs only its own model", npuPackIdleReason(pack, e4b, RuntimeBackend.AUTO))
        assertEquals("Settings run text on the GPU", npuPackIdleReason(pack, e2b, RuntimeBackend.GPU))
        assertEquals("No model is in use", npuPackIdleReason(pack, null, RuntimeBackend.AUTO))
    }
}

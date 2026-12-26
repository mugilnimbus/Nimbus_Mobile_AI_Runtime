package com.nimbus.ai.runtime

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DefaultModelTest {
    private fun model(id: String, capability: ModelCapability = ModelCapability.TEXT, accelerates: String? = null) =
        InstalledModel(id, id, "$id.litertlm", 1, "", setOf(capability), 8_192, "", "", accelerates)

    private val e2b = model("gemma-4-e2b-it")
    private val e4b = model("gemma-4-e4b-it")
    private val embedding = model("embedding", ModelCapability.EMBEDDING)
    private val pack = model("pack", accelerates = "gemma-4-e2b-it")

    @Test
    fun aPhoneWith12GbGetsE4bAndASmallerPhoneGetsE2b() {
        assertEquals(e4b.id, recommendedModelId(15_847_501_824)) // 16 GB, the reference phone
        assertEquals(e4b.id, recommendedModelId(11_300_000_000)) // 12 GB
        assertEquals(e2b.id, recommendedModelId(7_700_000_000)) // 8 GB
        assertTrue(publicModels.map { it.id }.containsAll(listOf(recommendedModelId(0), recommendedModelId(Long.MAX_VALUE))))
    }

    @Test
    fun theAutomaticDefaultIsTheRecommendedModelInAnyOrder() {
        assertEquals(e4b, automaticDefault(listOf(e2b, embedding, e4b), e4b.id))
        assertEquals(e2b, automaticDefault(listOf(e4b, e2b), e2b.id))
    }

    @Test
    fun theAutomaticDefaultIsAlwaysAChatModel() {
        assertEquals(e2b, automaticDefault(listOf(embedding, pack, e2b), e4b.id))
        assertNull(automaticDefault(listOf(embedding, pack), e4b.id))
    }

    @Test
    fun aDownloadDoesNotReplaceTheRecommendedDefault() {
        assertFalse(downloadBecomesDefault(e2b, currentDefaultId = e4b.id, recommendedId = e4b.id))
        assertTrue(downloadBecomesDefault(e4b, currentDefaultId = e2b.id, recommendedId = e4b.id))
        assertTrue(downloadBecomesDefault(e2b, currentDefaultId = null, recommendedId = e4b.id))
        assertFalse(downloadBecomesDefault(embedding, currentDefaultId = null, recommendedId = e4b.id))
    }
}

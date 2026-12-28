package com.nimbus.ai.runtime.models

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
    fun everyPhoneGetsE4b() {
        assertEquals(e4b.id, RECOMMENDED_MODEL)
        assertTrue(publicModels.any { it.id == RECOMMENDED_MODEL })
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

package com.nimbus.ai.runtime.models

import com.nimbus.ai.runtime.server.embed.tooManyTokens
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class EmbeddingModelTest {
    @Test
    fun theEmbeddingModelIsInTheCatalogButIsNeverAChatModel() {
        val embedding = publicModels.single { ModelCapability.EMBEDDING in it.capabilities }
        assertFalse(ModelCapability.TEXT in embedding.capabilities)
        assertTrue(embedding.url.contains("/resolve/8e39b14c46793eb93dbcda2aa21c6c7bf9779689/"))
        assertEquals(64, embedding.sha256!!.length)
    }

    @Test
    fun theTextOnlyModelOfTheBetaIsNotUsedAnyMore() {
        val old = InstalledModel("embeddinggemma-2-text-270m", "Old", "old.litertlm", 1, "", setOf(ModelCapability.EMBEDDING), 2_048, "", "")
        assertTrue(old.isRetired)
        assertFalse(old.copy(id = publicModels.single { ModelCapability.EMBEDDING in it.capabilities }.id).isRetired)
    }

    @Test
    fun theExactLengthOfATooLongTextComesFromTheEngine() {
        // The message of LiteRT-LM 0.21.0 on the phone.
        val refusal = "ComputeEmbedding failed: INVALID_ARGUMENT: ERROR: [embedding_engine_impl.cc:1814]\n└ Input sequence length (2608) exceeds maximum supported signature length (2048)."
        assertEquals(2_608, tooManyTokens(Exception(refusal)))
        assertNull(tooManyTokens(Exception("something else")))
    }
}

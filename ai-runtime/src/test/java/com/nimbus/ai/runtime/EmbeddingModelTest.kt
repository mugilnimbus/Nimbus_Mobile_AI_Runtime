package com.nimbus.ai.runtime

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.assertNull
import org.junit.Test
import com.nimbus.ai.runtime.server.embed.tooManyTokens

class EmbeddingModelTest {
    @Test
    fun theEmbeddingModelIsInTheCatalogButIsNeverAChatModel() {
        val embedding = publicModels.single { ModelCapability.EMBEDDING in it.capabilities }
        assertFalse(ModelCapability.TEXT in embedding.capabilities)
        assertTrue(embedding.url.contains("/resolve/9be6e8b90982095dc05c2bd162e4b954ee4dbac7/"))
        assertEquals(64, embedding.sha256!!.length)
    }

    @Test
    fun theExactLengthOfATooLongTextComesFromTheEngine() {
        // The message of LiteRT-LM 0.21.0 on the phone.
        val refusal = "ComputeEmbedding failed: INVALID_ARGUMENT: ERROR: [embedding_engine_impl.cc:1814]\n└ Input sequence length (2608) exceeds maximum supported signature length (2048)."
        assertEquals(2_608, tooManyTokens(Exception(refusal)))
        assertNull(tooManyTokens(Exception("something else")))
    }
}

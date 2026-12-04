package com.nimbus.ai.runtime

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class EmbeddingInputTest {
    @Test
    fun aStringOrAnArrayOfStringsIsAccepted() {
        assertEquals(listOf("rent paid"), embeddingInputs("rent paid"))
        assertEquals(listOf("a", "b"), embeddingInputs(listOf("a", "b")))
    }

    @Test
    fun badInputIsRefusedWithAReason() {
        assertThrows(IllegalArgumentException::class.java) { embeddingInputs(null) }
        assertThrows("token ids", IllegalArgumentException::class.java) { embeddingInputs(listOf(1, 2)) }
        assertThrows("empty", IllegalArgumentException::class.java) { embeddingInputs(emptyList<String>()) }
        assertThrows("blank", IllegalArgumentException::class.java) { embeddingInputs(" ") }
        assertThrows("too long", IllegalArgumentException::class.java) { embeddingInputs("x".repeat(RuntimeEmbeddings.MAX_INPUT_CHARACTERS + 1)) }
        val many = List(RuntimeEmbeddings.MAX_INPUTS + 1) { "t" }
        assertThrows("too many", IllegalArgumentException::class.java) { embeddingInputs(many) }
    }

    @Test
    fun theEmbeddingModelIsInTheCatalogButIsNeverAChatModel() {
        val embedding = publicModels.single { ModelCapability.EMBEDDING in it.capabilities }
        assertFalse(ModelCapability.TEXT in embedding.capabilities)
        assertTrue(embedding.url.contains("/resolve/9be6e8b90982095dc05c2bd162e4b954ee4dbac7/"))
        assertEquals(64, embedding.sha256!!.length)
    }
}

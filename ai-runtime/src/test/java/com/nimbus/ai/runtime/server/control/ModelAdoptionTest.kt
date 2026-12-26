package com.nimbus.ai.runtime.server.control

import com.nimbus.ai.runtime.publicModels
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.assertFalse
import org.junit.Test

class ModelAdoptionTest {
    private val e2b = publicModels.first { it.id == "gemma-4-e2b-it" }
    private val big = FileFacts(2_000_000_000L, 1L)

    @Test fun catalogFileMissingFromTheIndexIsACandidate() {
        val files = mapOf("gemma-4-e2b-it.litertlm" to big)
        assertEquals(listOf(e2b.id), adoptionCandidates(publicModels, emptySet(), files, emptySet()).map { it.id })
    }

    @Test fun aRetiredNpuPackIsNotAddedAgain() {
        val files = mapOf("gemma-4-e2b-it-npu.gguf" to big)
        assertEquals(emptyList<String>(), adoptionCandidates(publicModels, emptySet(), files, emptySet()).map { it.id })
    }

    @Test fun indexedModelIsNotHashedAgain() {
        val files = mapOf("gemma-4-e2b-it.litertlm" to big)
        assertEquals(emptyList<String>(), adoptionCandidates(publicModels, setOf(e2b.id), files, emptySet()).map { it.id })
    }

    @Test fun unfinishedDownloadAndUnknownFilesAreIgnored() {
        val files = mapOf("gemma-4-e2b-it.downloading" to big, "other.litertlm" to big, "gemma-4-e2b-it-npu-mtp.gguf" to FileFacts(59_235_872L, 1L))
        assertEquals(emptyList<String>(), adoptionCandidates(publicModels, emptySet(), files, emptySet()).map { it.id })
    }

    @Test fun tooSmallFileIsIgnored() {
        val files = mapOf("gemma-4-e2b-it.litertlm" to FileFacts(1024L, 1L))
        assertEquals(emptyList<String>(), adoptionCandidates(publicModels, emptySet(), files, emptySet()).map { it.id })
    }

    @Test fun rejectedFileIsSkippedUntilItChanges() {
        val name = "gemma-4-e2b-it.litertlm"
        val rejected = setOf(adoptionKey(name, big))
        assertEquals(emptyList<String>(), adoptionCandidates(publicModels, emptySet(), mapOf(name to big), rejected).map { it.id })
        val changed = mapOf(name to big.copy(modifiedMillis = 2L))
        assertEquals(listOf(e2b.id), adoptionCandidates(publicModels, emptySet(), changed, rejected).map { it.id })
    }

    @Test fun onlyAFileWithTheModelSignatureIsAccepted() {
        assertTrue(hasModelSignature("LITERTLM".toByteArray()))
        assertFalse(hasModelSignature("LITERTLX".toByteArray()))
        assertFalse(hasModelSignature("LITERT".toByteArray()))
        assertFalse(hasModelSignature(ByteArray(0)))
    }
}

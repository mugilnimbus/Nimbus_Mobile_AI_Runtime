package com.nimbus.ai.runtime

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** Which attachments a chat keeps for a rebuild. */
class HistoryMediaTest {
    private fun picture(size: Int) = HistoryMedia(ModelCapability.VISION, ByteArray(size))
    private fun turn(vararg media: HistoryMedia) = RuntimeHistoryMessage("user", "look", media = media.toList())
    private val answer = RuntimeHistoryMessage(RUNTIME_HISTORY_MODEL_ROLE, "ok")

    @Test
    fun aChatKeepsItsPicturesWhenTheyFit() {
        val history = listOf(turn(picture(10)), answer, turn(picture(20)))
        val kept = keepNewestMedia(history, maxBytes = 30, maxPictures = 4)
        assertEquals(listOf(10, 20), kept.flatMap { it.media }.map { it.bytes?.size })
        assertSame(answer, kept[1])
    }

    @Test
    fun theOldestPictureGoesFirstAndItsTurnStays() {
        val kept = keepNewestMedia(listOf(turn(picture(10)), answer, turn(picture(20))), maxBytes = 25, maxPictures = 4)
        assertEquals(3, kept.size)
        assertNull(kept[0].media.single().bytes)
        assertEquals("look", kept[0].content)
        assertEquals(20, kept[2].media.single().bytes?.size)
    }

    @Test
    fun theNumberOfPicturesIsLimitedButOtherFilesAreNotCounted() {
        val note = HistoryMedia(ModelCapability.TEXT, "text".encodeToByteArray())
        val kept = keepNewestMedia(listOf(turn(picture(1), note), turn(picture(1)), turn(picture(1))), maxBytes = 100, maxPictures = 2)
        assertNull(kept[0].media[0].bytes)
        assertEquals(4, kept[0].media[1].bytes?.size)
        assertTrue(kept.drop(1).all { it.media.single().bytes != null })
    }

    @Test
    fun aPictureTooLargeForTheChatDoesNotRemoveTheOthers() {
        val kept = keepNewestMedia(listOf(turn(picture(10)), turn(picture(500))), maxBytes = 100, maxPictures = 4)
        assertEquals(10, kept[0].media.single().bytes?.size)
        assertNull(kept[1].media.single().bytes)
    }

    @Test
    fun attachmentsCountInTheSizeOfAChat() {
        val plain = turn().characters
        assertTrue(estimatedTokenCount(turn(picture(5_000_000)).characters - plain) in 250..300)
        assertEquals(400, turn(HistoryMedia(ModelCapability.TEXT, ByteArray(400))).characters - plain)
        assertFalse(turn(HistoryMedia(ModelCapability.VISION, null)).characters == plain)
    }
}

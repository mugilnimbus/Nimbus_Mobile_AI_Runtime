package com.nimbus.ai.runtime.server.pictures

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PictureSizeTest {
    @Test fun `a small picture keeps its size`() = assertEquals(800 to 600, smallerSize(800, 600))

    @Test fun `a large picture keeps its shape and fits the pipe`() {
        listOf(8_160 to 6_120, 50_000_000 to 1, 1 to 50_000_000, 1_000 to 40_000, 4_096 to 4_096).forEach { (width, height) ->
            val (w, h) = smallerSize(width, height)
            assertTrue("$w x $h", w in 1..MAX_PICTURE_SIDE && h in 1..MAX_PICTURE_SIDE && w.toLong() * h <= 2_560_000)
        }
        val (w, h) = smallerSize(8_000, 6_000)
        assertEquals(4.0 / 3, w.toDouble() / h, 0.01)
    }
}

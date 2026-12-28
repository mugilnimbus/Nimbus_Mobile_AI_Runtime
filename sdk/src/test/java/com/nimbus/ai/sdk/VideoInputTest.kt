package com.nimbus.ai.sdk

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class VideoInputTest {
    private fun samples(vararg values: Int) = ByteBuffer.allocate(values.size * 2).order(ByteOrder.LITTLE_ENDIAN).apply { values.forEach { putShort(it.toShort()) } }.apply { flip() }
    private fun wav(sound: MonoSound) = ByteBuffer.wrap(sound.wav()!!).order(ByteOrder.LITTLE_ENDIAN)
    private fun values(wav: ByteBuffer) = (44 until wav.capacity() step 2).map { wav.getShort(it).toInt() }

    @Test fun `a short video gives one picture for each second and a long one gives 8 over its whole length`() {
        assertEquals(listOf(250L), pictureTimes(500))
        assertEquals(listOf(500L, 1_500L, 2_500L), pictureTimes(3_000))
        assertEquals(listOf(5_000L, 15_000L, 25_000L, 35_000L, 45_000L, 55_000L, 65_000L, 75_000L), pictureTimes(80_000))
        assertEquals("a video that does not know its length", listOf(0L), pictureTimes(0))
    }

    @Test fun `channels become one and negative samples stay right`() {
        val sound = MonoSound(44_100, 2).apply { add(samples(100, 300, -200, -400)) }
        val wav = wav(sound)
        assertEquals(44_100, wav.getInt(24))
        assertEquals(1, wav.getShort(22).toInt())
        assertEquals(4, wav.getInt(40))
        assertEquals(listOf(200, -300), values(wav))
    }

    @Test fun `a rate over 48 kHz goes down to what Nimbus AI accepts`() {
        val sound = MonoSound(96_000, 1).apply { add(samples(1, 2, 3)); add(samples(4, 5)) }
        assertEquals(48_000, wav(sound).getInt(24))
        assertEquals("the step goes on over two buffers", listOf(1, 3, 5), values(wav(sound)))
    }

    @Test fun `the sound stops after 30 seconds`() {
        val sound = MonoSound(8_000, 1)
        repeat(31) { sound.add(ByteBuffer.allocate(16_000)) }
        assertTrue(sound.isFull)
        assertEquals(30 * 8_000 * 2, wav(sound).getInt(40))
    }

    @Test fun `no sample gives no sound`() = assertNull(MonoSound(8_000, 1).wav())
}

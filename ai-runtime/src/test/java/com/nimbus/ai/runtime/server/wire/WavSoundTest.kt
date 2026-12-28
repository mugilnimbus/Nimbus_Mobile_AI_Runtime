package com.nimbus.ai.runtime.server.wire

import com.nimbus.ai.runtime.server.requests.ServerFailure
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

/** An app's WAV file is input that nobody can trust. */
class WavSoundTest {
    private fun wav(samples: ShortArray, channels: Int = 1, rate: Int = 16_000, bits: Int = 16, format: Int = 1, dataSize: Int = samples.size * 2, before: ByteArray = ByteArray(0)): ByteArray =
        ByteBuffer.allocate(44 + before.size + samples.size * 2).order(ByteOrder.LITTLE_ENDIAN).put("RIFF".toByteArray()).putInt(0).put("WAVEfmt ".toByteArray()).putInt(16)
            .putShort(format.toShort()).putShort(channels.toShort()).putInt(rate).putInt(rate * channels * 2).putShort((channels * 2).toShort()).putShort(bits.toShort())
            .put(before).put("data".toByteArray()).putInt(dataSize).also { samples.forEach(it::putShort) }.array()
    private fun code(file: ByteArray) = assertThrows(ServerFailure::class.java) { WavSound.clean(file) }.code

    @Test fun `a good file stays as it is`() {
        val clean = WavSound.clean(wav(shortArrayOf(1, -2, 3)))
        assertArrayEquals(byteArrayOf(1, 0, -2, -1, 3, 0), clean.copyOfRange(44, 50))
        assertArrayEquals("cleaning again changes nothing", clean, WavSound.clean(clean))
    }

    @Test fun `two channels become one`() = assertArrayEquals(byteArrayOf(2, 0, 6, 0), WavSound.clean(wav(shortArrayOf(1, 3, 5, 7), channels = 2)).copyOfRange(44, 48))

    @Test fun `other parts of the file are left out`() {
        val note = "LIST".toByteArray() + byteArrayOf(3, 0, 0, 0, 9, 9, 9, 0)
        assertEquals(46, WavSound.clean(wav(shortArrayOf(5), before = note)).size)
    }

    @Test fun `a size beyond the end is cut`() {
        assertEquals(48, WavSound.clean(wav(shortArrayOf(1, 2), dataSize = -1)).size)
        assertEquals(48, WavSound.clean(wav(shortArrayOf(1, 2), dataSize = Int.MAX_VALUE)).size)
    }

    @Test fun `what the contract does not allow is refused`() {
        listOf(ByteArray(0), ByteArray(100), wav(shortArrayOf()), wav(shortArrayOf(1), channels = 3), wav(shortArrayOf(1), channels = 0), wav(shortArrayOf(1), rate = 7_999),
            wav(shortArrayOf(1), rate = 96_000), wav(shortArrayOf(1), bits = 8), wav(shortArrayOf(1), format = 3)).forEach { assertEquals("INVALID_REQUEST", code(it)) }
        assertEquals("INPUT_TOO_LARGE", code(wav(ShortArray(8_000 * 30 + 1), rate = 8_000)))
        WavSound.clean(wav(ShortArray(8_000 * 30), rate = 8_000))
    }

    @Test fun `a cut file never breaks the reader`() {
        val whole = wav(shortArrayOf(1, 2, 3))
        whole.indices.forEach { runCatching { WavSound.clean(whole.copyOf(it)) }.exceptionOrNull()?.let { error -> assertEquals("length $it", ServerFailure::class.java, error.javaClass) } }
    }
}

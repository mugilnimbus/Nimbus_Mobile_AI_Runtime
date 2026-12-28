package com.nimbus.ai.runtime.server.wire

import com.nimbus.ai.api.NimbusErrorCode
import com.nimbus.ai.runtime.server.requests.ServerFailure
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Reads the WAV of an app and writes a new one, so no byte that this code did not understand reaches the engine. */
internal object WavSound {
    /** 30 seconds at 48 kHz in two channels, and room for the other parts of the file. */
    const val MAX_BYTES = 6_000_000
    private const val MAX_SECONDS = 30
    private const val PCM = 1
    private const val EXTENSIBLE = 0xFFFE

    /** The same sound with one channel. */
    fun clean(file: ByteArray): ByteArray {
        val input = ByteBuffer.wrap(file).order(ByteOrder.LITTLE_ENDIAN)
        if (file.size < 12 || name(input, 0) != "RIFF" || name(input, 8) != "WAVE") invalid("The audio is not a WAV file")
        var channels = 0
        var rate = 0
        var at = 12
        while (at <= file.size - 8) {
            val size = input.getInt(at + 4).toLong() and 0xFFFFFFFFL
            val start = at + 8
            when (name(input, at)) {
                "fmt " -> {
                    if (size < 16 || size > file.size - start) invalid("The WAV file is damaged")
                    val format = input.getShort(start).toInt() and 0xFFFF
                    val exact = if (format == EXTENSIBLE && size >= 26) input.getShort(start + 24).toInt() and 0xFFFF else format
                    channels = input.getShort(start + 2).toInt()
                    rate = input.getInt(start + 4)
                    if (exact != PCM || input.getShort(start + 14).toInt() != 16) invalid("The audio must be 16-bit PCM")
                    if (channels !in 1..2) invalid("The audio must have 1 or 2 channels")
                    if (rate !in 8_000..48_000) invalid("The audio must have 8 to 48 kHz")
                }
                "data" -> {
                    if (channels == 0) invalid("The WAV file is damaged")
                    // A recorder that streams writes a size that is too large. The file then ends the sound.
                    val frames = (minOf(size, (file.size - start).toLong()) / (2 * channels)).toInt()
                    if (frames == 0) invalid("The audio is empty")
                    if (frames > rate.toLong() * MAX_SECONDS) throw ServerFailure(NimbusErrorCode.INPUT_TOO_LARGE, "The audio is longer than $MAX_SECONDS seconds")
                    return write(input, start, frames, channels, rate)
                }
            }
            val next = start + size + (size and 1)
            if (next > file.size) break
            at = next.toInt()
        }
        invalid("The WAV file has no sound")
    }

    private fun write(input: ByteBuffer, start: Int, frames: Int, channels: Int, rate: Int): ByteArray {
        val output = ByteBuffer.allocate(44 + frames * 2).order(ByteOrder.LITTLE_ENDIAN)
        output.put("RIFF".toByteArray()).putInt(36 + frames * 2).put("WAVEfmt ".toByteArray()).putInt(16).putShort(PCM.toShort()).putShort(1)
            .putInt(rate).putInt(rate * 2).putShort(2).putShort(16).put("data".toByteArray()).putInt(frames * 2)
        repeat(frames) { frame ->
            var sum = 0
            repeat(channels) { sum += input.getShort(start + (frame * channels + it) * 2) }
            output.putShort((sum / channels).toShort())
        }
        return output.array()
    }

    private fun name(input: ByteBuffer, at: Int) = String(ByteArray(4) { input.get(at + it) }, Charsets.ISO_8859_1)
    private fun invalid(message: String): Nothing = throw ServerFailure(NimbusErrorCode.INVALID_REQUEST, message)
}

package com.nimbus.ai.sdk

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.net.Uri
import com.nimbus.ai.api.NimbusErrorCode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * One input for a video of your app: a picture of each second, at most 8 spread over the whole video, and the first
 * 30 seconds of its sound. Your app decodes the video, so Nimbus AI never gets the file.
 *
 * Throws a [NimbusException] with `INVALID_REQUEST` if Android cannot read the video.
 * @param text goes into the same vector, for example a title.
 */
public suspend fun EmbeddingInput.Companion.video(context: Context, video: Uri, text: String = ""): EmbeddingInput = withContext(Dispatchers.IO) {
    try {
        EmbeddingInput(text, pictures(context, video) + listOfNotNull(sound(context, video)))
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: Exception) {
        throw NimbusException(sdkError(NimbusErrorCode.INVALID_REQUEST, "The video cannot be read: ${error.javaClass.simpleName}"))
    }
}

private fun CoroutineScope.pictures(context: Context, video: Uri): List<Attachment> {
    val reader = MediaMetadataRetriever()
    try {
        reader.setDataSource(context, video)
        val durationMs = checkNotNull(reader.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)).toLong()
        val pictures = pictureTimes(durationMs).mapNotNull { time ->
            ensureActive()
            reader.getScaledFrameAtTime(time * 1_000, MediaMetadataRetriever.OPTION_CLOSEST, PICTURE_SIDE, PICTURE_SIDE)?.let { frame ->
                Attachment.image(ByteArrayOutputStream().also { frame.compress(Bitmap.CompressFormat.JPEG, 90, it) }.toByteArray()).also { frame.recycle() }
            }
        }
        check(pictures.isNotEmpty())
        return pictures
    } finally {
        reader.release()
    }
}

/** The middle of each part of the video, in milliseconds. */
internal fun pictureTimes(durationMs: Long): List<Long> {
    val count = ((durationMs + 999) / 1_000).coerceIn(1, MOST_PICTURES)
    return (0 until count).map { durationMs * (2 * it + 1) / (2 * count) }
}

/** Null for a video without sound. */
private fun CoroutineScope.sound(context: Context, video: Uri): Attachment? {
    val reader = MediaExtractor()
    try {
        reader.setDataSource(context, video, null)
        val track = (0 until reader.trackCount).firstOrNull { reader.getTrackFormat(it).getString(MediaFormat.KEY_MIME).orEmpty().startsWith("audio/") } ?: return null
        reader.selectTrack(track)
        val format = reader.getTrackFormat(track)
        val decoder = MediaCodec.createDecoderByType(format.getString(MediaFormat.KEY_MIME)!!)
        try {
            decoder.configure(format, null, null, 0)
            decoder.start()
            return decode(reader, decoder)
        } finally {
            decoder.release()
        }
    } finally {
        reader.release()
    }
}

private fun CoroutineScope.decode(reader: MediaExtractor, decoder: MediaCodec): Attachment? {
    var sound: MonoSound? = null
    val info = MediaCodec.BufferInfo()
    var read = false
    while (sound?.isFull != true) {
        ensureActive()
        if (!read) {
            val place = decoder.dequeueInputBuffer(WAIT_US)
            if (place >= 0) {
                val size = reader.readSampleData(decoder.getInputBuffer(place)!!, 0)
                read = size < 0
                decoder.queueInputBuffer(place, 0, size.coerceAtLeast(0), reader.sampleTime.coerceAtLeast(0), if (read) MediaCodec.BUFFER_FLAG_END_OF_STREAM else 0)
                reader.advance()
            }
        }
        val place = decoder.dequeueOutputBuffer(info, WAIT_US)
        if (place < 0) continue
        val made = sound ?: decoder.outputFormat.let { MonoSound(it.getInteger(MediaFormat.KEY_SAMPLE_RATE), it.getInteger(MediaFormat.KEY_CHANNEL_COUNT)) }.also { sound = it }
        val data = decoder.getOutputBuffer(place)!!
        data.position(info.offset).limit(info.offset + info.size)
        made.add(data.order(ByteOrder.nativeOrder()))
        decoder.releaseOutputBuffer(place, false)
        if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
    }
    return sound?.wav()?.let(Attachment::audio)
}

/** Joins 16-bit sound into one channel of at most 48 kHz and 30 seconds, as the contract asks. */
internal class MonoSound(rate: Int, private val channels: Int) {
    private val step = (rate + MOST_HZ - 1) / MOST_HZ
    private val hz = rate / step
    private val most = hz * MOST_SECONDS
    private val samples = ByteArrayOutputStream()
    private var seen = 0
    private var kept = 0
    val isFull: Boolean get() = kept == most

    fun add(data: ByteBuffer) {
        val shorts = data.asShortBuffer()
        while (shorts.remaining() >= channels && !isFull) {
            var sum = 0
            repeat(channels) { sum += shorts.get() }
            if (seen++ % step != 0) continue
            val value = sum / channels
            samples.write(value)
            samples.write(value shr 8)
            kept++
        }
    }

    /** Null without a sample. */
    fun wav(): ByteArray? {
        if (kept == 0) return null
        val size = kept * 2
        return ByteBuffer.allocate(44 + size).order(ByteOrder.LITTLE_ENDIAN)
            .put("RIFF".toByteArray()).putInt(36 + size).put("WAVEfmt ".toByteArray()).putInt(16).putShort(1).putShort(1)
            .putInt(hz).putInt(hz * 2).putShort(2).putShort(16).put("data".toByteArray()).putInt(size).put(samples.toByteArray()).array()
    }
}

private const val MOST_PICTURES = 8L
/** Larger than what the model reads from one picture. */
private const val PICTURE_SIDE = 768
private const val MOST_HZ = 48_000
private const val MOST_SECONDS = 30
private const val WAIT_US = 10_000L

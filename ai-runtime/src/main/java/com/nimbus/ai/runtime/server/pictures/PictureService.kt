package com.nimbus.ai.runtime.server.pictures

import android.app.Service
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.ColorSpace
import android.graphics.ImageDecoder
import android.os.IBinder
import android.os.ParcelFileDescriptor
import android.os.Process
import android.os.SystemClock
import com.nimbus.ai.runtime.pictures.IPictureDecoder
import com.nimbus.ai.runtime.server.wire.PipeReader
import com.nimbus.ai.runtime.server.wire.RequestReader
import java.io.DataOutputStream
import java.nio.ByteBuffer

/**
 * Decodes the pictures of one request in a process without permissions, files or network: docs/adr/0008.
 * It reads the picture straight from the app's pipe, so the server never holds bytes that it did not make itself.
 */
class PictureService : Service() {
    private val binder = object : IPictureDecoder.Stub() {
        override fun decode(picture: ParcelFileDescriptor, pixels: ParcelFileDescriptor) {
            DataOutputStream(ParcelFileDescriptor.AutoCloseOutputStream(pixels).buffered(65_536)).use { output ->
                try {
                    val bitmap = picture.use(::read)
                    val bytes = ByteBuffer.allocate(bitmap.byteCount).also(bitmap::copyPixelsToBuffer)
                    output.writeInt(PictureResult.OK)
                    output.writeInt(bitmap.width)
                    output.writeInt(bitmap.height)
                    output.write(bytes.array())
                } catch (_: PipeReader.TooLarge) {
                    output.writeInt(PictureResult.TOO_LARGE)
                } catch (_: PipeReader.TooSlow) {
                    output.writeInt(PictureResult.TOO_SLOW)
                } catch (_: TooManyPixels) {
                    output.writeInt(PictureResult.TOO_MANY_PIXELS)
                } catch (_: Exception) {
                    output.writeInt(PictureResult.NOT_A_PICTURE)
                }
            }
        }
    }

    private class TooManyPixels : RuntimeException()

    private fun read(picture: ParcelFileDescriptor): Bitmap {
        val bytes = PipeReader.read(picture, PictureResult.MAX_BYTES, SystemClock.elapsedRealtime() + RequestReader.READ_TIME_MS)
        val decoded = ImageDecoder.decodeBitmap(ImageDecoder.createSource(ByteBuffer.wrap(bytes))) { decoder, info, _ ->
            // This runs after the header was read and before the pixels are decoded.
            require(info.mimeType in formats)
            if (info.size.width.toLong() * info.size.height > PictureResult.MAX_PIXELS) throw TooManyPixels()
            val size = smallerSize(info.size.width, info.size.height)
            decoder.setTargetSize(size.first, size.second)
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            decoder.setTargetColorSpace(ColorSpace.get(ColorSpace.Named.SRGB))
        }
        return if (decoded.config == Bitmap.Config.ARGB_8888) decoded else decoded.copy(Bitmap.Config.ARGB_8888, false)
    }

    override fun onBind(intent: Intent?): IBinder = binder

    override fun onUnbind(intent: Intent?): Boolean {
        // The request has its pictures. Android would keep the empty process for a while.
        Process.killProcess(Process.myPid())
        return false
    }

    private companion object {
        val formats = setOf("image/jpeg", "image/png", "image/webp")
    }
}

/** What the picture process says first. After [OK] come the width, the height and the pixels, four bytes each. */
internal object PictureResult {
    const val OK = 0
    const val NOT_A_PICTURE = 1
    const val TOO_LARGE = 2
    const val TOO_MANY_PIXELS = 3
    const val TOO_SLOW = 4

    const val MAX_BYTES = 26_214_400
    const val MAX_PIXELS = 50_000_000L
}

internal const val MAX_PICTURE_SIDE = 4_096
private const val MAX_PICTURE_PIXELS = 2_560_000.0

/** The size for the model: at most 2.56 megapixels, so a long receipt stays readable. It never makes a picture larger. */
internal fun smallerSize(width: Int, height: Int): Pair<Int, Int> {
    val scale = minOf(1.0, kotlin.math.sqrt(MAX_PICTURE_PIXELS / (width.toDouble() * height)), MAX_PICTURE_SIDE.toDouble() / maxOf(width, height))
    return (width * scale).toInt().coerceAtLeast(1) to (height * scale).toInt().coerceAtLeast(1)
}

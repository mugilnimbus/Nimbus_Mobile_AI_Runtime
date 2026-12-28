package com.nimbus.ai.runtime.server.pictures

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.graphics.Bitmap
import android.os.IBinder
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import com.nimbus.ai.api.NimbusErrorCode
import com.nimbus.ai.runtime.pictures.IPictureDecoder
import com.nimbus.ai.runtime.server.requests.ServerFailure
import com.nimbus.ai.runtime.server.wire.PipeReader
import com.nimbus.ai.runtime.server.wire.RequestReader
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.util.UUID
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull

/** Gets clean pictures out of the isolated process. Each request has a process of its own, so no picture meets one of another app. */
internal class PictureReader(private val context: Context) {
    private val places = Semaphore(PROCESSES)

    /** The pictures as new JPEG files, in order. */
    suspend fun read(pictures: List<ParcelFileDescriptor>): List<ByteArray> = places.withPermit {
        val arrived = CompletableDeferred<IBinder?>()
        val connection = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName, service: IBinder) { arrived.complete(service) }
            override fun onServiceDisconnected(name: ComponentName) = Unit
            override fun onBindingDied(name: ComponentName) { arrived.complete(null) }
            override fun onNullBinding(name: ComponentName) { arrived.complete(null) }
        }
        try {
            val known = context.bindIsolatedService(Intent(context, PictureService::class.java), Context.BIND_AUTO_CREATE, "p" + UUID.randomUUID().toString().replace("-", ""), context.mainExecutor, connection)
            val decoder = if (known) withTimeoutOrNull(START_MS) { arrived.await() } else null
            if (decoder == null) throw ServerFailure(NimbusErrorCode.INTERNAL, "The picture process did not start")
            pictures.map { read(IPictureDecoder.Stub.asInterface(decoder), it) }
        } finally {
            runCatching { context.unbindService(connection) }
        }
    }

    private fun read(decoder: IPictureDecoder, picture: ParcelFileDescriptor): ByteArray {
        val (source, sink) = ParcelFileDescriptor.createPipe()
        val bytes = source.use {
            try {
                sink.use { decoder.decode(picture, it) }
                PipeReader.read(source, MAX_ANSWER_BYTES, SystemClock.elapsedRealtime() + RequestReader.READ_TIME_MS + DECODE_MS)
            } catch (_: PipeReader.TooSlow) {
                throw unreadable()
            } catch (_: PipeReader.TooLarge) {
                throw unreadable()
            } catch (_: IOException) {
                throw unreadable()
            } catch (_: android.os.RemoteException) {
                throw unreadable()
            }
        }
        return cleanPicture(bytes)
    }

    private fun cleanPicture(bytes: ByteArray): ByteArray {
        val answer = ByteBuffer.wrap(bytes)
        if (answer.remaining() < Int.SIZE_BYTES) throw unreadable()
        when (answer.getInt()) {
            PictureResult.OK -> Unit
            PictureResult.TOO_LARGE -> throw ServerFailure(NimbusErrorCode.INPUT_TOO_LARGE, "A picture is larger than 25 MB")
            PictureResult.TOO_MANY_PIXELS -> throw ServerFailure(NimbusErrorCode.INPUT_TOO_LARGE, "A picture has more than 50 megapixels")
            PictureResult.TOO_SLOW -> throw RequestReader.tooSlow("A picture")
            else -> throw unreadable()
        }
        // The other process read bytes of an app, so its numbers are checked like those of the app.
        if (answer.remaining() < 2 * Int.SIZE_BYTES) throw unreadable()
        val width = answer.getInt()
        val height = answer.getInt()
        if (width !in 1..MAX_PICTURE_SIDE || height !in 1..MAX_PICTURE_SIDE || answer.remaining().toLong() != width.toLong() * height * 4) throw unreadable()
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        bitmap.copyPixelsFromBuffer(answer)
        // A see-through picture gets a white ground, as on a page. JPEG would make it black.
        val solid = if (bitmap.hasAlpha()) Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).also { page ->
            android.graphics.Canvas(page).apply { drawColor(android.graphics.Color.WHITE); drawBitmap(bitmap, 0f, 0f, null) }
        } else bitmap
        return ByteArrayOutputStream().also { solid.compress(Bitmap.CompressFormat.JPEG, 95, it) }.toByteArray()
    }

    private fun unreadable() = ServerFailure(NimbusErrorCode.INVALID_REQUEST, "A picture is damaged, or it is not JPEG, PNG or WebP")

    private companion object {
        const val PROCESSES = 3
        const val START_MS = 10_000L
        const val DECODE_MS = 10_000L
        const val MAX_ANSWER_BYTES = 3 * Int.SIZE_BYTES + 2_560_000 * 4
    }
}

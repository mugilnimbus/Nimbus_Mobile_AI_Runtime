package com.nimbus.ai.runtime.server.wire

import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import android.system.StructPollfd
import java.io.ByteArrayOutputStream
import java.io.IOException

/** Reads a pipe of another process, which could stop writing or write without an end. */
internal object PipeReader {
    class TooLarge : IOException()
    class TooSlow : IOException()

    /** A file could change between a check and its use, and other kinds could block for ever. */
    fun isPipe(source: ParcelFileDescriptor): Boolean = runCatching { OsConstants.S_ISFIFO(Os.fstat(source.fileDescriptor).st_mode) }.getOrDefault(false)

    /** Everything up to the end of the pipe. [until] is a time of [SystemClock.elapsedRealtime]. */
    fun read(source: ParcelFileDescriptor, limit: Int, until: Long): ByteArray {
        val bytes = ByteArrayOutputStream()
        val buffer = ByteArray(65_536)
        val poll = StructPollfd().apply { fd = source.fileDescriptor; events = OsConstants.POLLIN.toShort() }
        while (true) {
            val left = until - SystemClock.elapsedRealtime()
            if (left <= 0) throw TooSlow()
            try {
                if (Os.poll(arrayOf(poll), left.toInt()) == 0) continue
                val count = Os.read(source.fileDescriptor, buffer, 0, buffer.size)
                if (count <= 0) return bytes.toByteArray()
                bytes.write(buffer, 0, count)
            } catch (error: ErrnoException) {
                if (error.errno != OsConstants.EINTR) throw IOException(error)
            }
            if (bytes.size() > limit) throw TooLarge()
        }
    }
}

package com.nimbus.ai.runtime.server.wire

import android.os.ParcelFileDescriptor
import com.nimbus.ai.api.NimbusApi
import com.nimbus.ai.api.NimbusErrorCode
import com.nimbus.ai.runtime.server.requests.ServerFailure
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException

/** Reads the request text from a pipe, with a size limit and a time limit. */
internal object RequestReader {
    fun read(source: ParcelFileDescriptor, until: Long): String {
        val bytes = readPart(source, "The request", NimbusApi.MAX_REQUEST_BYTES, "1 MB", until)
        return try {
            Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString()
        } catch (_: CharacterCodingException) {
            throw ServerFailure(NimbusErrorCode.INVALID_REQUEST, "The request is not UTF-8 text")
        }
    }

    fun readPart(source: ParcelFileDescriptor, name: String, limit: Int, limitText: String, until: Long): ByteArray {
        requirePipe(source, name)
        return try {
            PipeReader.read(source, limit, until)
        } catch (_: PipeReader.TooLarge) {
            throw ServerFailure(NimbusErrorCode.INPUT_TOO_LARGE, "$name is larger than $limitText")
        } catch (_: PipeReader.TooSlow) {
            throw tooSlow(name)
        } catch (_: IOException) {
            throw ServerFailure(NimbusErrorCode.INVALID_REQUEST, "$name could not be read")
        }
    }

    fun requirePipe(source: ParcelFileDescriptor, name: String) {
        if (!PipeReader.isPipe(source)) throw ServerFailure(NimbusErrorCode.INVALID_REQUEST, "$name must be a pipe")
    }

    fun tooSlow(name: String) = ServerFailure(NimbusErrorCode.INVALID_REQUEST, "$name did not arrive in 10 seconds")

    const val READ_TIME_MS = 10_000L
}

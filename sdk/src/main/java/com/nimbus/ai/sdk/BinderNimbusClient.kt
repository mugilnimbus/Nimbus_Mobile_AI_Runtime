package com.nimbus.ai.sdk

import android.content.Context
import android.os.IBinder
import android.os.ParcelFileDescriptor
import android.os.RemoteException
import com.nimbus.ai.api.INimbusCallback
import com.nimbus.ai.api.INimbusService
import com.nimbus.ai.api.NimbusErrorCode
import com.nimbus.ai.api.NimbusEventType
import com.nimbus.ai.sdk.Wire.isFinal
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONException
import org.json.JSONObject
import java.io.IOException
import java.util.UUID

internal class BinderNimbusClient(context: Context, target: NimbusTarget) : NimbusClient {
    private val link = NimbusLink(context, target)
    private val writers = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override suspend fun availability(): Availability = withContext(Dispatchers.IO) {
        try {
            if (JSONObject(link.open().info).optBoolean("access")) Availability.READY else Availability.ACCESS_REQUIRED
        } catch (error: NimbusException) {
            when (error.error.code) {
                NimbusErrorCode.NOT_INSTALLED -> Availability.NOT_INSTALLED
                NimbusErrorCode.UNTRUSTED_SERVER -> Availability.UNTRUSTED_SERVER
                NimbusErrorCode.API_NOT_SUPPORTED -> Availability.UPDATE_REQUIRED
                else -> Availability.CANNOT_START
            }
        } catch (_: RemoteException) {
            Availability.CANNOT_START
        }
    }

    override suspend fun status(): NimbusStatus = withContext(Dispatchers.IO) {
        val json = try {
            JSONObject(link.open().status)
        } catch (_: RemoteException) {
            throw NimbusException(sdkError(NimbusErrorCode.SERVER_STOPPED, "Nimbus AI stopped"))
        }
        json.optJSONObject("error")?.let {
            throw NimbusException(sdkError(it.optString("code"), "The person has not allowed this app"))
        }
        Wire.status(json)
    }

    override fun respond(request: NimbusRequest): Flow<NimbusEvent> = flow {
        val body = try {
            Wire.request(request).toByteArray()
        } catch (_: JSONException) {
            emit(NimbusEvent.Failed(sdkError(NimbusErrorCode.INVALID_REQUEST, "A tool or the reply schema is not a JSON object")))
            return@flow
        }
        val failure = exchange(listOf(body) + Wire.attachments(request).map { it.bytes }, request.timeoutMs, { id, pipes, callback -> respond(id, pipes.first(), pipes.drop(1).toTypedArray(), callback) }) { json ->
            val event = Wire.event(json) ?: return@exchange Seen.PROGRESS
            emit(event)
            when {
                event.isFinal -> Seen.END
                event is NimbusEvent.TextDelta || event is NimbusEvent.ReasoningDelta || event is NimbusEvent.ToolCall -> Seen.RESULT
                else -> Seen.PROGRESS
            }
        }
        failure?.let { emit(NimbusEvent.Failed(it)) }
    }.flowOn(Dispatchers.IO)

    override suspend fun embed(inputs: List<EmbeddingInput>, dimensions: Int, priority: Priority): Embeddings = withContext(Dispatchers.IO) {
        val body = Wire.embeddingRequest(inputs, dimensions, priority, EMBED_TIMEOUT_MS).toByteArray()
        val vectors = arrayOfNulls<FloatArray>(inputs.size)
        var made: Embeddings? = null
        var refused: NimbusError? = null
        val failure = exchange(listOf(body) + inputs.flatMap { it.attachments }.map { it.bytes }, EMBED_TIMEOUT_MS, { id, pipes, callback -> embed(id, pipes.first(), pipes.drop(1).toTypedArray(), callback) }) { json ->
            when (json.optString("type")) {
                NimbusEventType.EMBEDDING -> Seen.RESULT.also { vectors[json.getInt("index")] = Wire.vector(json) }
                NimbusEventType.COMPLETED -> Seen.END.also { made = Embeddings(vectors.filterNotNull(), json.getString("embeddingModelId"), json.getInt("dimensions")) }
                NimbusEventType.FAILED -> Seen.END.also { refused = Wire.error(json) }
                NimbusEventType.CANCELLED -> Seen.END
                else -> Seen.PROGRESS
            }
        }
        made?.takeIf { it.vectors.size == inputs.size }
            ?: throw NimbusException(failure ?: refused ?: sdkError(NimbusErrorCode.INTERNAL, "Nimbus AI did not return every vector"))
    }

    /** What an event means for the exchange. */
    private enum class Seen { PROGRESS, RESULT, END }
    private enum class Outcome { ENDED, STOPPED_BEFORE_RESULT, STOPPED }

    /**
     * Sends one request and gives its events to [take]. It sends the request once more if the server stopped before any
     * part of the result arrived. Returns the error of the SDK itself, or null if the server gave the ending.
     */
    private suspend fun exchange(parts: List<ByteArray>, timeoutMs: Long, call: INimbusService.(String, List<ParcelFileDescriptor>, INimbusCallback) -> Unit, take: suspend (JSONObject) -> Seen): NimbusError? {
        // The repeat has the same ID, so Nimbus AI counts a crash of both only once.
        val requestId = UUID.randomUUID().toString()
        try {
            repeat(2) {
                when (attempt(requestId, parts, timeoutMs, call, take)) {
                    Outcome.ENDED -> return null
                    Outcome.STOPPED -> return stopped
                    Outcome.STOPPED_BEFORE_RESULT -> Unit
                }
            }
        } catch (error: NimbusException) {
            return error.error
        }
        return stopped
    }

    private val stopped get() = sdkError(NimbusErrorCode.SERVER_STOPPED, "Nimbus AI stopped during the request")

    private suspend fun attempt(requestId: String, parts: List<ByteArray>, timeoutMs: Long, call: INimbusService.(String, List<ParcelFileDescriptor>, INimbusCallback) -> Unit, take: suspend (JSONObject) -> Seen): Outcome {
        val service = link.open()
        // Null means that the server stopped.
        val arrived = Channel<String?>(Channel.UNLIMITED)
        val callback = object : INimbusCallback.Stub() {
            override fun onEvent(event: String) { arrived.trySend(event) }
        }
        val died = IBinder.DeathRecipient { arrived.trySend(null) }
        var result = false
        var ended = false
        try {
            service.asBinder().linkToDeath(died, 0)
            send(parts) { service.call(requestId, it, callback) }
            var expected = 1
            return withTimeoutOrNull(timeoutMs + LATE_MS) {
                while (true) {
                    val text = arrived.receive() ?: break
                    val json = JSONObject(text)
                    if (json.optString("requestId") != requestId || json.optInt("sequence") != expected) {
                        throw NimbusException(sdkError(NimbusErrorCode.SERVER_STOPPED, "An event of Nimbus AI is missing"))
                    }
                    when (take(json)) {
                        Seen.PROGRESS -> Unit
                        Seen.RESULT -> result = true
                        Seen.END -> ended = true
                    }
                    if (expected % ACK_EVERY == 0 || ended) runCatching { service.ack(requestId, expected) }
                    if (ended) return@withTimeoutOrNull Outcome.ENDED
                    expected++
                }
                link.lost(service)
                ended = true
                if (result) Outcome.STOPPED else Outcome.STOPPED_BEFORE_RESULT
            } ?: Outcome.STOPPED
        } catch (_: RemoteException) {
            link.lost(service)
            ended = true
            return if (result) Outcome.STOPPED else Outcome.STOPPED_BEFORE_RESULT
        } finally {
            runCatching { service.asBinder().unlinkToDeath(died, 0) }
            // The app stopped waiting, or no final event came: the server must not go on.
            if (!ended) withContext(NonCancellable) { runCatching { service.cancel(requestId) } }
        }
    }

    /** Gives the server one pipe for each part, and fills all of them at the same time. */
    private fun send(parts: List<ByteArray>, call: (List<ParcelFileDescriptor>) -> Unit) {
        val pipes = parts.map { ParcelFileDescriptor.createPipe() }
        try {
            call(pipes.map { it[0] })
        } catch (error: Exception) {
            pipes.forEach { it[1].close() }
            throw error
        } finally {
            pipes.forEach { it[0].close() }
        }
        // The server reads while this writes. Before the call, a full pipe would block for ever.
        pipes.forEachIndexed { index, pipe ->
            writers.launch {
                try {
                    ParcelFileDescriptor.AutoCloseOutputStream(pipe[1]).use { it.write(parts[index]) }
                } catch (_: IOException) {
                    // The server refused the request and closed the pipe. Its event says why.
                }
            }
        }
    }

    override fun close() = link.close()

    private companion object {
        const val LATE_MS = 10_000L
        const val EMBED_TIMEOUT_MS = 240_000L
        const val ACK_EVERY = 16
    }
}

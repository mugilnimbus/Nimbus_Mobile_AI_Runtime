package com.nimbus.ai.runtime.server

import android.app.Service
import android.content.Intent
import android.os.Binder
import android.os.IBinder
import android.os.ParcelFileDescriptor
import android.os.RemoteException
import android.os.SystemClock
import android.util.Log
import com.nimbus.ai.api.INimbusCallback
import com.nimbus.ai.api.INimbusService
import com.nimbus.ai.api.NimbusApi
import com.nimbus.ai.api.NimbusErrorCode
import com.nimbus.ai.api.NimbusPermission
import com.nimbus.ai.runtime.BuildConfig
import com.nimbus.ai.runtime.models.inputs
import com.nimbus.ai.runtime.server.embed.EmbeddingWork
import com.nimbus.ai.runtime.server.engine.AnswerWork
import com.nimbus.ai.runtime.server.queue.Lane
import com.nimbus.ai.runtime.server.queue.Ticket
import com.nimbus.ai.runtime.server.requests.Caller
import com.nimbus.ai.runtime.server.requests.MediaData
import com.nimbus.ai.runtime.server.requests.MediaKind
import com.nimbus.ai.runtime.server.requests.ServerFailure
import com.nimbus.ai.runtime.server.requests.ServerTurn
import com.nimbus.ai.runtime.server.wire.EventStream
import com.nimbus.ai.runtime.server.wire.RequestParser
import com.nimbus.ai.runtime.server.wire.RequestReader
import com.nimbus.ai.runtime.server.wire.WavSound
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject

/**
 * The server process's front door for client apps: docs/API.md. It lives in its own process, so a crash of the
 * engine leaves the screen open. This class only connects Android to the gate, the queue and the engine.
 */
class NimbusService : Service() {
    private val core by lazy { ServerCore.get(this) }
    private val access get() = core.access
    private val model get() = core.model
    private val queue get() = core.queue
    private val scope get() = core.scope
    private val foreground get() = core.foreground

    override fun onCreate() {
        super.onCreate()
        core.serviceStarted()
    }

    override fun onBind(intent: Intent?): IBinder? {
        if (intent?.action != NimbusApi.ACTION_SERVE) return null
        model.appsConnected(true)
        return binder
    }

    override fun onRebind(intent: Intent?) = model.appsConnected(true)

    override fun onUnbind(intent: Intent?): Boolean {
        model.appsConnected(false)
        return true
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        foreground.show(this)
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        foreground.gone(this)
        core.serviceEnded(service = true)
        super.onDestroy()
    }

    private val binder = object : INimbusService.Stub() {
        override fun getInfo(): String {
            // The caller is read first in every method: on another thread Android would name Nimbus AI itself.
            val uid = Binder.getCallingUid()
            val granted = ownIdentity { runCatching { access.granted(access.caller(uid)) }.getOrDefault(emptySet()) }
            return JSONObject().put("apiVersion", NimbusApi.VERSION).put("appVersion", BuildConfig.VERSION_NAME)
                .put("access", granted.isNotEmpty()).put("granted", JSONArray(granted.sorted())).toString()
        }

        override fun getStatus(): String {
            val uid = Binder.getCallingUid()
            val granted = ownIdentity { runCatching { access.granted(access.caller(uid)) }.getOrDefault(emptySet()) }
            if (granted.isEmpty()) return JSONObject().put("error", JSONObject().put("code", NimbusErrorCode.ACCESS_REQUIRED)).toString()
            return ownIdentity {
                val chosen = model.chosenModel()
                JSONObject().put("apiVersion", NimbusApi.VERSION).put("appVersion", BuildConfig.VERSION_NAME).put("ready", chosen != null)
                    .apply { chosen?.let { put("modelId", it.id).put("modelName", it.name) } }
                    .put("loaded", chosen != null && model.loadedModelId == chosen.id).put("inputs", JSONArray(chosen?.inputs.orEmpty()))
                    .put("contextTokens", model.contextTokens(chosen)).put("embeddings", core.embeddings.installedModel() != null).put("granted", JSONArray(granted.sorted())).toString()
            }
        }

        override fun respond(requestId: String?, request: ParcelFileDescriptor?, files: Array<out ParcelFileDescriptor>?, callback: INimbusCallback?) {
            val uid = Binder.getCallingUid()
            ownIdentity { accept(uid, Lane.ANSWERS, requestId, request, files, callback) }
        }

        override fun embed(requestId: String?, request: ParcelFileDescriptor?, files: Array<out ParcelFileDescriptor>?, callback: INimbusCallback?) {
            val uid = Binder.getCallingUid()
            ownIdentity { accept(uid, Lane.EMBEDDINGS, requestId, request, files, callback) }
        }

        override fun cancel(requestId: String?) {
            val uid = Binder.getCallingUid()
            queue.stop(Caller(uid, ""), requestId ?: return) { it.cancelled() }
        }

        override fun ack(requestId: String?, sequence: Int) {
            val uid = Binder.getCallingUid()
            queue.acknowledge(Caller(uid, ""), requestId ?: return, sequence)
        }
    }

    private fun accept(uid: Int, lane: Lane, requestId: String?, request: ParcelFileDescriptor?, files: Array<out ParcelFileDescriptor>?, callback: INimbusCallback?) {
        val arrived = SystemClock.elapsedRealtime()
        val parts = files.orEmpty().toList()
        fun close() { request?.close(); parts.forEach { runCatching { it.close() } } }
        if (requestId == null || callback == null || request == null) return close()
        var ticket: Ticket? = null
        val events = EventStream(requestId.take(MAX_ID_CHARACTERS), callback::onEvent) { ticket?.let { queue.delivered(it) } }
        try {
            if (requestId.isBlank() || requestId.length > MAX_ID_CHARACTERS) throw ServerFailure(NimbusErrorCode.INVALID_REQUEST, "requestId must be a UUID")
            val caller = access.caller(uid)
            access.require(caller, permission(lane))
            core.crashes.requireNotPaused(caller)
            val most = if (lane == Lane.EMBEDDINGS) NimbusApi.MAX_EMBEDDING_ATTACHMENTS else NimbusApi.MAX_ATTACHMENTS
            if (parts.size > most) throw ServerFailure(NimbusErrorCode.INPUT_TOO_LARGE, "This request can have at most $most attachments")
            // The place is taken before the first byte is read, so a refused request costs no memory.
            val accepted = Ticket(caller, requestId, events, lane)
            val died = IBinder.DeathRecipient { queue.stop(accepted) { it.abandon() } }
            // Set before the place is taken, because the person can remove the access at any moment after that.
            accepted.left = { left(accepted, callback, died) }
            queue.reserve(accepted)
            ticket = accepted
            foreground.workStarted()
            try {
                callback.asBinder().linkToDeath(died, 0)
            } catch (_: RemoteException) {
                queue.stop(accepted) { it.abandon() }
            }
            scope.launch(Dispatchers.IO) { try { readAndSubmit(accepted, request, parts, arrived) } finally { close() } }
        } catch (failure: ServerFailure) {
            close()
            events.fail(failure)
        }
    }

    /** The request gave its place back. */
    private fun left(ticket: Ticket, callback: INimbusCallback, died: IBinder.DeathRecipient) {
        runCatching { callback.asBinder().unlinkToDeath(died, 0) }
        core.held.give(ticket.heldBytes)
        core.recent.add(ticket.record())
        foreground.workEnded()
        core.control.changed()
    }

    private suspend fun readAndSubmit(ticket: Ticket, source: ParcelFileDescriptor, files: List<ParcelFileDescriptor>, arrived: Long) {
        try {
            val text = RequestReader.read(source, arrived + RequestReader.READ_TIME_MS)
            hold(ticket, text.length * 2L)
            val work = when (ticket.lane) {
                Lane.ANSWERS -> RequestParser.parse(text, files.size).let { asked ->
                    val media = readMedia(ticket, asked.turns.filterIsInstance<ServerTurn.User>(), files)
                    // The request cannot say who sent it, so the owner of its chat comes from Android.
                    AnswerWork(model, asked.copy(turns = asked.turns.map { if (it is ServerTurn.User) it.with(media) else it }, chat = asked.chat?.copy(uid = ticket.caller.uid)))
                }
                Lane.EMBEDDINGS -> RequestParser.parseEmbeddings(text, files.size).let { asked ->
                    val media = readMedia(ticket, asked.inputs, files)
                    EmbeddingWork(core.embeddings, asked.copy(inputs = asked.inputs.map { it.with(media) }))
                }
            }
            queue.submit(ticket, work, SystemClock.elapsedRealtime() - arrived)
        } catch (failure: ServerFailure) {
            queue.stop(ticket) { it.fail(failure) }
        } catch (error: Exception) {
            Log.w(TAG, "A request could not be read: ${error.javaClass.simpleName}")
            queue.stop(ticket) { it.fail(ServerFailure(NimbusErrorCode.INTERNAL, "Nimbus AI could not read the request")) }
        }
    }

    private fun hold(ticket: Ticket, bytes: Long) {
        core.held.take(bytes)
        // A request that already ended gave its data back before this.
        if (!queue.holds(ticket) { ticket.heldBytes += bytes }) core.held.give(bytes)
    }

    /** The content of the attachments of [messages], by their position. */
    private suspend fun readMedia(ticket: Ticket, messages: List<ServerTurn.User>, files: List<ParcelFileDescriptor>): Map<Int, MediaData> {
        val parts = messages.flatMap { it.media }
        val pictures = parts.filter { it.kind == MediaKind.IMAGE }
        val sounds = parts.filter { it.kind == MediaKind.AUDIO }
        if (pictures.isNotEmpty()) access.require(ticket.caller, NimbusPermission.IMAGES)
        if (sounds.isNotEmpty()) access.require(ticket.caller, NimbusPermission.AUDIO)
        files.forEach { RequestReader.requirePipe(it, "An attachment") }
        val read = HashMap<Int, MediaData>()
        sounds.forEach { sound ->
            val file = RequestReader.readPart(files[sound.file], "The audio", WavSound.MAX_BYTES, "30 seconds of 16-bit sound", SystemClock.elapsedRealtime() + RequestReader.READ_TIME_MS)
            read[sound.file] = MediaData(WavSound.clean(file).also { hold(ticket, it.size.toLong()) })
        }
        if (pictures.isNotEmpty()) core.pictures.read(pictures.map { files[it.file] }).forEachIndexed { index, bytes ->
            hold(ticket, bytes.size.toLong())
            read[pictures[index].file] = MediaData(bytes)
        }
        return read
    }

    private fun ServerTurn.User.with(read: Map<Int, MediaData>) = copy(media = media.map { it.copy(data = read[it.file]) })

    private inline fun <T> ownIdentity(action: () -> T): T {
        val token = Binder.clearCallingIdentity()
        try { return action() } finally { Binder.restoreCallingIdentity(token) }
    }

    private companion object {
        const val TAG = "NimbusServer"
        const val MAX_ID_CHARACTERS = 64
    }
}

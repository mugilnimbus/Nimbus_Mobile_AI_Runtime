package com.nimbus.ai.runtime.server.control

import android.app.DownloadManager
import android.content.Context
import android.os.ParcelFileDescriptor
import android.os.RemoteCallbackList
import android.util.Log
import com.nimbus.ai.api.NimbusErrorCode
import com.nimbus.ai.runtime.control.AppGrant
import com.nimbus.ai.runtime.control.ControlAction
import com.nimbus.ai.runtime.control.INimbusStateCallback
import com.nimbus.ai.runtime.control.Problem
import com.nimbus.ai.runtime.control.ServerSettings
import com.nimbus.ai.runtime.control.ServerState
import com.nimbus.ai.runtime.models.DownloadStillFinalizingException
import com.nimbus.ai.runtime.models.RuntimeModelStore
import com.nimbus.ai.runtime.models.publicModels
import com.nimbus.ai.runtime.server.access.Access
import com.nimbus.ai.runtime.server.embed.EmbeddingHost
import com.nimbus.ai.runtime.server.engine.ModelHost
import com.nimbus.ai.runtime.server.gpu.GpuCrashGuard
import com.nimbus.ai.runtime.server.gpu.SearchGpuCrashGuard
import com.nimbus.ai.runtime.server.lifecycle.Foreground
import com.nimbus.ai.runtime.server.lifecycle.e4bMemory
import com.nimbus.ai.runtime.server.queue.RequestQueue
import com.nimbus.ai.runtime.server.requests.ServerFailure
import com.nimbus.ai.runtime.server.settings.SettingsStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject

/** Runs the screen's commands and tells it the state of the server. It also finishes model downloads. */
internal class ControlDesk(
    private val context: Context,
    private val scope: CoroutineScope,
    private val access: Access,
    private val settings: SettingsStore,
    private val models: RuntimeModelStore,
    private val model: ModelHost,
    private val embeddings: EmbeddingHost,
    private val queue: RequestQueue,
    private val foreground: Foreground,
    private val recent: RecentRequests
) {
    private val screens: RemoteCallbackList<INimbusStateCallback> = object : RemoteCallbackList<INimbusStateCallback>() {
        override fun onCallbackDied(callback: INimbusStateCallback) = screensChanged()
    }
    private val signal = Channel<Unit>(Channel.CONFLATED)
    /** One change of the model files at a time. */
    private val files = Mutex()
    @Volatile private var fileWork: String? = null
    @Volatile private var problem: Problem? = null
    private var problems = 0
    private var downloadWatch: Job? = null

    fun start() {
        scope.launch(Dispatchers.IO) {
            for (change in signal) {
                try {
                    publish()
                } catch (error: Exception) {
                    if (error is CancellationException) throw error
                    Log.w(TAG, "The state could not be sent: ${error.javaClass.simpleName}")
                }
                delay(STATE_INTERVAL_MS)
            }
        }
        scope.launch(Dispatchers.IO) {
            // Model files that were moved back after a reinstall are listed again once their checksums match.
            files.withLock {
                runCatching { models.removeLeftovers() }
                runCatching { models.adoptVerifiedFiles() }
            }
            changed()
            if (models.pending() != null) watchDownload()
        }
    }

    fun changed() { signal.trySend(Unit) }

    fun watch(callback: INimbusStateCallback) {
        screens.register(callback)
        screensChanged()
        changed()
    }

    fun unwatch(callback: INimbusStateCallback) {
        screens.unregister(callback)
        screensChanged()
    }

    /** True while a model file is being downloaded, checked or changed. */
    val busy: Boolean get() = files.isLocked || downloadWatch?.isActive == true

    /** Android finished a download, maybe while no screen and no app was open. Returns when its model is installed or refused. */
    suspend fun downloadEnded() {
        watchDownload()
        downloadWatch?.join()
    }

    private fun screensChanged() { model.screenOpen(screens.registeredCallbackCount > 0) }

    fun command(json: String, file: ParcelFileDescriptor?) {
        scope.launch(Dispatchers.IO) {
            try {
                file.use { run(JSONObject(json), it) }
            } catch (failure: ServerFailure) {
                refuse(failure.code, failure.message.orEmpty())
            } catch (error: Exception) {
                if (error is CancellationException) throw error
                // These messages are written in this package for the person.
                val known = error is IllegalArgumentException || error is IllegalStateException
                refuse(NimbusErrorCode.INVALID_REQUEST, error.message.takeIf { known } ?: "That did not work. Try again")
            }
            changed()
        }
    }

    private suspend fun run(command: JSONObject, file: ParcelFileDescriptor?) {
        problem = null
        val id = command.optString("model_id")
        when (command.optString("action")) {
            ControlAction.LOAD_MODEL -> {
                foreground.workStarted()
                try { model.load(id) } finally { foreground.workEnded() }
            }
            ControlAction.UNLOAD_MODEL -> if (!model.unload("You unloaded it")) busy()
            ControlAction.UNLOAD_SEARCH -> if (!embeddings.unload("You unloaded it")) busy()
            ControlAction.SET_DEFAULT_MODEL -> files.withLock { models.activate(id); model.defaultChosen() }
            ControlAction.DELETE_MODEL -> files.withLock {
                var free = false
                embeddings.withoutModel(id) {
                    free = model.withoutModel(id) { require(models.delete(id)) { "The model could not be removed" } }
                }
                if (!free) busy()
            }
            ControlAction.DOWNLOAD_MODEL -> {
                val offer = requireNotNull(publicModels.firstOrNull { it.id == id }) { "Unknown model" }
                files.withLock { models.startDownload(offer) }
                watchDownload()
            }
            ControlAction.CANCEL_DOWNLOAD -> files.withLock { models.cancelDownload() }
            ControlAction.IMPORT_MODEL -> files.withLock {
                val source = requireNotNull(file) { "The selected model could not be opened" }
                working("Copying and checking the model") {
                    models.import(command.optString("name"), ParcelFileDescriptor.AutoCloseInputStream(source)).getOrThrow()
                }
            }
            ControlAction.SET_SETTING -> settings.set(command.getString("key"), command.get("value"))
            ControlAction.RETRY_GPU -> {
                GpuCrashGuard(context).reset()
                SearchGpuCrashGuard(context).reset()
                model.unload("The GPU gets a new try")
                embeddings.unload("The GPU gets a new try")
            }
            ControlAction.GRANT -> access.allow(AppGrant.of(command))
            ControlAction.REVOKE -> {
                val app = command.getString("package")
                // First the grant, so that no request can start between the two steps.
                access.remove(app)
                queue.stopAll(app) { it.fail(ServerFailure(NimbusErrorCode.ACCESS_REQUIRED, "The person removed the access of this app")) }
                model.forgetChats()
            }
            else -> throw IllegalArgumentException("Unknown command")
        }
    }

    private fun busy(): Nothing = throw ServerFailure(NimbusErrorCode.BUSY, "Wait for the answer that is being written")

    @Synchronized private fun refuse(code: String, message: String) {
        problem = Problem(++problems, code, message)
        changed()
    }

    private suspend fun working(what: String, action: suspend () -> Unit) {
        fileWork = what
        changed()
        try { action() } finally { fileWork = null }
    }

    /** Follows the download until its model is installed, failed or cancelled. Android does the download itself. */
    @Synchronized private fun watchDownload() {
        if (downloadWatch?.isActive == true) return
        downloadWatch = scope.launch(Dispatchers.IO) {
            while (true) {
                val download = models.pending() ?: break
                when (download.status) {
                    DownloadManager.STATUS_SUCCESSFUL -> files.withLock {
                        working("Checking the downloaded model") {
                            models.finishDownload(download).onFailure {
                                if (it !is DownloadStillFinalizingException) refuse(NimbusErrorCode.INTERNAL, "${it.message}. The file was removed. Download it again")
                            }
                        }
                    }
                    DownloadManager.STATUS_FAILED -> {
                        files.withLock { models.finishDownload(download) }
                        refuse(NimbusErrorCode.INTERNAL, "The model download failed (reason ${download.reason})")
                    }
                }
                changed()
                delay(if (download.status == DownloadManager.STATUS_SUCCESSFUL) FINALIZE_RETRY_MS else DOWNLOAD_INTERVAL_MS)
            }
            changed()
        }
    }

    private suspend fun publish() = withContext(Dispatchers.IO) {
        val count = screens.beginBroadcast()
        try {
            if (count == 0) return@withContext
            val text = state().toJson().toString()
            repeat(count) { runCatching { screens.getBroadcastItem(it).onState(text) } }
        } finally {
            screens.finishBroadcast()
        }
    }

    private fun state(): ServerState {
        val open = queue.open()
        return ServerState(
            models = models.installed(), defaultId = models.active()?.id, engine = model.state, searchLoaded = embeddings.isLoaded, download = models.pending(),
            fileWork = fileWork, running = open.running, waiting = open.waiting, recent = recent.list(), settings = settings.current,
            contextMemory = ServerSettings.CONTEXT_CHOICES.associateWith(::e4bMemory),
            damaged = models.installed().filter(models::isDamaged).map { it.id }.toSet(),
            apps = access.current(), gpuBlocked = GpuCrashGuard(context).knownUnsafe(), problem = problem
        )
    }

    private companion object {
        const val TAG = "NimbusServer"
        const val STATE_INTERVAL_MS = 250L
        const val DOWNLOAD_INTERVAL_MS = 1_000L
        const val FINALIZE_RETRY_MS = 5_000L
    }
}

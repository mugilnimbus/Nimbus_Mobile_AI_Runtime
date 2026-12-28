package com.nimbus.ai.runtime.server

import android.content.ComponentCallbacks2
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.os.SystemClock
import android.util.Log
import com.nimbus.ai.api.NimbusPermission
import com.nimbus.ai.runtime.MainActivity
import com.nimbus.ai.runtime.models.RuntimeModelStore
import com.nimbus.ai.runtime.server.access.Access
import com.nimbus.ai.runtime.server.access.CrashMarks
import com.nimbus.ai.runtime.server.access.GrantStore
import com.nimbus.ai.runtime.server.control.ControlDesk
import com.nimbus.ai.runtime.server.control.RecentRequests
import com.nimbus.ai.runtime.server.embed.EmbeddingHost
import com.nimbus.ai.runtime.server.engine.ModelHost
import com.nimbus.ai.runtime.server.lifecycle.Foreground
import com.nimbus.ai.runtime.server.lifecycle.trimReleasesEngine
import com.nimbus.ai.runtime.server.pictures.PictureReader
import com.nimbus.ai.runtime.server.queue.AnswerGate
import com.nimbus.ai.runtime.server.queue.HeldData
import com.nimbus.ai.runtime.server.queue.Lane
import com.nimbus.ai.runtime.server.queue.RequestQueue
import com.nimbus.ai.runtime.server.queue.Ticket
import com.nimbus.ai.runtime.server.settings.SettingsStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/** The last check before the engine starts: the person can remove an app while its request waits. */
private class RequestGate(private val access: Access, private val crashes: CrashMarks) : AnswerGate {
    override fun begin(ticket: Ticket) {
        access.require(ticket.caller, permission(ticket.lane))
        crashes.requireNotPaused(ticket.caller)
        crashes.started(ticket.caller, ticket.requestId, ticket.lane)
    }

    override fun end(ticket: Ticket) = crashes.ended(ticket.lane)
}

internal fun permission(lane: Lane): String = when (lane) {
    Lane.ANSWERS -> NimbusPermission.CHAT
    Lane.EMBEDDINGS -> NimbusPermission.EMBEDDINGS
}

/** The parts of the server process. It outlives a service object: Android can end one and make a new one while the model stays. */
internal class ServerCore private constructor(context: Context) {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    val access = Access(context, GrantStore(context))
    val crashes = CrashMarks(context)
    val settings = SettingsStore(context)
    val models = RuntimeModelStore(context)
    val model = ModelHost(context, scope, models, settings)
    val embeddings = EmbeddingHost(context, models, settings) { loaded, unload -> model.watch(loaded, { false }, unload) }
    val queue = RequestQueue(scope, RequestGate(access, crashes))
    val foreground = Foreground(context, Intent(context, NimbusService::class.java), Intent(context, MainActivity::class.java), { model.loaded || embeddings.isLoaded }) { unload("Android can freeze Nimbus AI now") }
    private val stored = context.getSharedPreferences("recent_requests", Context.MODE_PRIVATE)
    val recent = RecentRequests(stored.getString("list", null)) { stored.edit().putString("list", it).apply() }
    val held = HeldData()
    val pictures = PictureReader(context)
    val control = ControlDesk(context, scope, access, settings, models, model, embeddings, queue, foreground, recent)

    init {
        model.changed = control::changed
        model.unloaded = foreground::modelLeft
        embeddings.unloaded = foreground::modelLeft
        embeddings.changed = control::changed
        queue.changed = control::changed
        context.registerComponentCallbacks(object : ComponentCallbacks2 {
            override fun onTrimMemory(level: Int) {
                if (trimReleasesEngine(level)) unload("Android asked for memory")
            }
            override fun onConfigurationChanged(newConfig: Configuration) = Unit
            @Deprecated("Deprecated in Java")
            override fun onLowMemory() = unload("Android reported low memory")
        })
        control.start()
    }

    private val main = Handler(Looper.getMainLooper())
    private var services = 0

    fun serviceStarted() { main.post { services++ } }

    /** A service is gone, or a receiver is done. The process ends soon if nothing needs it. */
    fun serviceEnded(service: Boolean = false) {
        main.post { if (service) services-- }
        endSoon()
    }

    private fun endSoon() {
        val due = SystemClock.uptimeMillis() + UNUSED_MS
        main.postAtTime({
            // Late means that Android froze the process in between. It is awake again, maybe because someone needs it, so it looks once more.
            if (SystemClock.uptimeMillis() - due < LATE_MS) endIfUnused() else endSoon()
        }, due)
    }

    /** Without an app, a screen, a model and a download, the process would only hold memory. The next request starts it again. */
    private fun endIfUnused() {
        val open = queue.open()
        if (services > 0 || model.loaded || embeddings.isLoaded || control.busy || open.running != null || open.waiting.isNotEmpty()) return
        Log.i("NimbusServer", "The server ends: nobody uses it")
        Process.killProcess(Process.myPid())
    }

    /** Gives the memory of every model back that no request uses. */
    private fun unload(reason: String) {
        scope.launch { embeddings.unload(reason); model.unload(reason) }
    }

    companion object {
        private const val UNUSED_MS = 1_000L
        private const val LATE_MS = 500L
        @Volatile private var instance: ServerCore? = null
        fun get(context: Context): ServerCore = instance ?: synchronized(this) {
            instance ?: ServerCore(context.applicationContext).also { instance = it }
        }
    }
}

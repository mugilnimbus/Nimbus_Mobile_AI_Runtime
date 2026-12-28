package com.nimbus.ai.runtime

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.os.RemoteException
import com.nimbus.ai.runtime.control.CONTROL_SERVICE
import com.nimbus.ai.runtime.control.EngineState
import com.nimbus.ai.runtime.control.INimbusControl
import com.nimbus.ai.runtime.control.INimbusStateCallback
import com.nimbus.ai.runtime.control.ServerState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONObject

/**
 * The screen's connection to the server process. The screen never opens a file of the server: it sends commands and
 * shows the state that comes back. Use it on the main thread.
 */
internal class ServerLink(private val context: Context) {
    private val handler = Handler(Looper.getMainLooper())
    private val _state = MutableStateFlow<ServerState?>(null)
    private var control: INimbusControl? = null
    private var wanted = false
    private var bound = false

    /** The newest state, or null until the server has answered. The last state stays while the server starts again. */
    val state: StateFlow<ServerState?> = _state.asStateFlow()

    private val callback = object : INimbusStateCallback.Stub() {
        override fun onState(json: String) { _state.value = ServerState.of(JSONObject(json)) }
    }

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName, service: IBinder) {
            control = INimbusControl.Stub.asInterface(service)
            try { control?.watch(callback) } catch (_: RemoteException) { connectAgain() }
        }

        override fun onServiceDisconnected(name: ComponentName) = connectAgain()
        override fun onBindingDied(name: ComponentName) = connectAgain()
    }

    fun open() {
        wanted = true
        if (bound) return
        bound = context.bindService(Intent(CONTROL_SERVICE).setPackage(context.packageName), connection, Context.BIND_AUTO_CREATE)
        if (!bound) connectAgain()
    }

    fun close() {
        wanted = false
        handler.removeCallbacksAndMessages(null)
        runCatching { control?.unwatch(callback) }
        drop()
    }

    /** False if the server is not there. */
    fun send(action: String, vararg fields: Pair<String, Any>, file: ParcelFileDescriptor? = null): Boolean {
        val json = JSONObject().put("action", action).apply { fields.forEach { (name, value) -> put(name, value) } }
        return try {
            control?.command(json.toString(), file) != null
        } catch (_: RemoteException) {
            false
        } finally {
            file?.close()
        }
    }

    /** The server process ended. HyperOS refuses Android's own restart, so this makes a new connection. */
    private fun connectAgain() {
        drop()
        // Nothing is loaded or running in a process that ended.
        _state.value = _state.value?.copy(engine = EngineState(), running = null, waiting = emptyList(), fileWork = null, problem = null)
        handler.removeCallbacksAndMessages(null)
        if (wanted) handler.postDelayed(::open, RECONNECT_MS)
    }

    private fun drop() {
        control = null
        runCatching { context.unbindService(connection) }
        bound = false
    }

    private companion object { const val RECONNECT_MS = 1_000L }
}

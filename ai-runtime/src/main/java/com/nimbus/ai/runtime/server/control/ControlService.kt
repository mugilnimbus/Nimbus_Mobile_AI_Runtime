package com.nimbus.ai.runtime.server.control

import android.app.Service
import android.content.Intent
import android.os.Binder
import android.os.IBinder
import android.os.ParcelFileDescriptor
import android.os.Process
import com.nimbus.ai.runtime.control.INimbusControl
import com.nimbus.ai.runtime.control.INimbusStateCallback
import com.nimbus.ai.runtime.server.ServerCore

/** The screen's door to the server process. It is not exported, and each method also checks who calls. */
class ControlService : Service() {
    private val core by lazy { ServerCore.get(this) }
    private val desk get() = core.control

    override fun onCreate() {
        super.onCreate()
        core.serviceStarted()
    }

    override fun onDestroy() {
        core.serviceEnded(service = true)
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder = binder

    private val binder = object : INimbusControl.Stub() {
        override fun command(json: String?, file: ParcelFileDescriptor?) {
            if (Binder.getCallingUid() != Process.myUid()) file?.close()
            onlyNimbusAi()
            desk.command(json ?: return, file)
        }

        override fun watch(callback: INimbusStateCallback?) {
            onlyNimbusAi()
            desk.watch(callback ?: return)
        }

        override fun unwatch(callback: INimbusStateCallback?) {
            onlyNimbusAi()
            desk.unwatch(callback ?: return)
        }
    }

    private fun onlyNimbusAi() {
        if (Binder.getCallingUid() != Process.myUid()) throw SecurityException("Only Nimbus AI can use this service")
    }
}

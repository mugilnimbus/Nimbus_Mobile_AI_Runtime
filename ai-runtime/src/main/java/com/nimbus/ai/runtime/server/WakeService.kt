package com.nimbus.ai.runtime.server

import android.app.Service
import android.content.Intent
import android.os.IBinder

/**
 * A client connects to it when the server does not answer: docs/adr/0009. It runs in the process of the screen, and the
 * connection alone makes the phone wake Nimbus AI. It gives nothing to the client.
 */
class WakeService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null
}

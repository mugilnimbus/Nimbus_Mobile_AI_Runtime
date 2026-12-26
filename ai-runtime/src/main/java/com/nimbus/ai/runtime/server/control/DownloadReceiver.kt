package com.nimbus.ai.runtime.server.control

import android.app.DownloadManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.nimbus.ai.runtime.server.ServerCore
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** Checks and installs a downloaded model while Nimbus AI is closed. Only Android can send this action. */
class DownloadReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != DownloadManager.ACTION_DOWNLOAD_COMPLETE) return
        val core = ServerCore.get(context)
        val work = goAsync()
        core.scope.launch {
            // Android allows a receiver about a minute. The next start of the server goes on with the rest.
            try { withTimeoutOrNull(50_000) { core.control.downloadEnded() } } finally { work.finish(); core.serviceEnded() }
        }
    }
}

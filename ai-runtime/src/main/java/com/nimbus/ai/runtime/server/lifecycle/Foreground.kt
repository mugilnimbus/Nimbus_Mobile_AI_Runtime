package com.nimbus.ai.runtime.server.lifecycle

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Handler
import android.os.Looper
import android.util.Log
import com.nimbus.ai.runtime.R

/**
 * Keeps the process unfrozen while work runs or a model is in memory. HyperOS freezes a process some seconds after it
 * leaves the foreground, and a frozen process never gives the memory of its model back.
 *
 * It belongs to the process and not to the service, because Android can end the service and make a new one.
 *
 * @param service starts the service that calls [show].
 * @param screen opens when the person taps the notification.
 */
internal class Foreground(
    private val context: Context,
    private val service: Intent,
    private val screen: Intent,
    private val modelLoaded: () -> Boolean,
    private val giveMemoryBack: () -> Unit
) {
    private val handler = Handler(Looper.getMainLooper())
    private var active = 0
    private var starting = false
    /** The service that shows the notification now. */
    private var shownBy: Service? = null

    fun workStarted() {
        handler.post {
            active++
            if (shownBy != null || starting) return@post
            starting = true
            runCatching { context.startForegroundService(service) }.onFailure {
                // Android refuses this when no visible app is bound. The work then runs with the priority of its client.
                starting = false
                Log.w(TAG, "Not in the foreground: ${it.javaClass.simpleName}")
            }
        }
    }

    fun workEnded() {
        handler.post { active--; leaveIfUnused(null) }
    }

    fun modelLeft() {
        handler.post { leaveIfUnused(null) }
    }

    /** Android started [service] for [workStarted]. Main thread. */
    fun show(service: Service) {
        val manager = service.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel(CHANNEL, "Answers for apps", NotificationManager.IMPORTANCE_LOW))
        val open = PendingIntent.getActivity(service, 0, screen, PendingIntent.FLAG_IMMUTABLE)
        val notification = Notification.Builder(service, CHANNEL)
            .setSmallIcon(R.drawable.ic_ai_runtime).setContentTitle("Nimbus AI is ready for your apps")
            .setContentText("The model is in memory. It leaves by itself when no app needs it.").setContentIntent(open).setOngoing(true).build()
        runCatching {
            service.startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        }.onSuccess { shownBy = service }.onFailure { Log.w(TAG, "Not in the foreground: ${it.javaClass.simpleName}") }
        starting = false
        leaveIfUnused(service)
    }

    /** Android ended [service]. Main thread. */
    fun gone(service: Service) {
        if (shownBy !== service) return
        shownBy = null
        leaveIfUnused(null)
    }

    private fun leaveIfUnused(started: Service?) {
        // Android ends an app that stops a starting foreground service before its notification shows.
        if (active > 0 || starting) return
        if (!modelLoaded()) {
            val service = shownBy ?: started ?: return
            shownBy = null
            service.stopForeground(Service.STOP_FOREGROUND_REMOVE)
            service.stopSelf()
        } else if (shownBy == null) {
            giveMemoryBack()
        }
    }

    private companion object {
        const val TAG = "NimbusServer"
        const val CHANNEL = "inference_work"
        const val NOTIFICATION_ID = 43
    }
}

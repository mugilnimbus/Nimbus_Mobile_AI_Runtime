package com.nimbus.ai.runtime

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.util.Log

/**
 * Keeps Nimbus AI in the foreground while an app's request runs, and for a short grace period after it.
 *
 * Without it, a request from an app runs in a bound service only. Some Android builds (HyperOS, for one)
 * freeze such a process a few seconds after the request starts, so the model stops with no error until
 * the user opens Nimbus AI. A foreground service with a visible notification is not frozen.
 */
class InferenceWorkService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return START_NOT_STICKY
        }
        val notification = notification()
        if (Build.VERSION.SDK_INT >= 34) startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        else startForeground(NOTIFICATION_ID, notification)
        return START_NOT_STICKY
    }

    private fun notification(): Notification {
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel(CHANNEL, "Answers for apps", NotificationManager.IMPORTANCE_LOW))
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_ai_runtime)
            .setContentTitle("Answering for an app")
            .setContentText("The model runs on this phone. Nothing leaves it.")
            .setContentIntent(open)
            .setOngoing(true)
            .build()
    }

    companion object {
        private const val TAG = "NimbusWork"
        private const val CHANNEL = "inference_work"
        private const val NOTIFICATION_ID = 42
        private const val ACTION_STOP = "com.nimbus.ai.runtime.STOP_WORK"
        /** An app often sends its next turn (a tool result) right after a reply. */
        private const val GRACE_MS = 60_000L

        private val handler = Handler(Looper.getMainLooper())
        private var active = 0
        private var stopPending: Runnable? = null

        /** Call when an app's request starts. Every call needs one [end]. */
        fun begin(context: Context) {
            val app = context.applicationContext
            handler.post {
                stopPending?.let(handler::removeCallbacks)
                stopPending = null
                active++
                if (active == 1) {
                    // Allowed here: the calling app is visible and bound to this process.
                    runCatching { app.startForegroundService(Intent(app, InferenceWorkService::class.java)) }
                        .onFailure { Log.w(TAG, "Could not keep the runtime in the foreground: ${it.javaClass.simpleName}") }
                }
            }
        }

        fun end(context: Context) {
            val app = context.applicationContext
            handler.post {
                if (active == 0) return@post
                active--
                if (active > 0) return@post
                val stop = Runnable {
                    stopPending = null
                    if (active == 0) runCatching { app.startService(Intent(app, InferenceWorkService::class.java).setAction(ACTION_STOP)) }
                }
                stopPending = stop
                handler.postDelayed(stop, GRACE_MS)
            }
        }
    }
}

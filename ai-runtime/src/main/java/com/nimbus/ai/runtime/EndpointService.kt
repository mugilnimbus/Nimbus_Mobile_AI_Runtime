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
import android.os.IBinder

/** Hosts the local endpoint while the user has it turned on. A visible notification says that it runs. */
class EndpointService : Service() {
    private var server: LocalEndpointServer? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopEverything()
            return START_NOT_STICKY
        }
        val notification = notification()
        if (Build.VERSION.SDK_INT >= 34) startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        else startForeground(NOTIFICATION_ID, notification)
        if (server == null) {
            val created = LocalEndpointServer(applicationContext, RuntimeCoordinator.get(applicationContext).engine)
            val started = runCatching { created.start() }
            if (started.isFailure) {
                // start() closes whatever it opened. The most likely cause is another app holding the port or socket name.
                lastStartError = "Could not open 127.0.0.1:${LocalEndpointServer.DEFAULT_PORT} or the local socket. Another app may be using it."
                stopEverything()
                return START_NOT_STICKY
            }
            lastStartError = null
            server = created
            running = true
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        server?.stop()
        server = null
        running = false
        super.onDestroy()
    }

    private fun stopEverything() {
        server?.stop()
        server = null
        running = false
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun notification(): Notification {
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel(CHANNEL, "Local AI endpoint", NotificationManager.IMPORTANCE_LOW))
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val stop = PendingIntent.getService(this, 1, Intent(this, EndpointService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE)
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_ai_runtime)
            .setContentTitle("Local AI endpoint is on")
            .setContentText("Apps you allowed can use the model at 127.0.0.1:${LocalEndpointServer.DEFAULT_PORT}")
            .setContentIntent(open)
            .addAction(Notification.Action.Builder(null, "Turn off", stop).build())
            .setOngoing(true)
            .build()
    }

    companion object {
        private const val CHANNEL = "endpoint"
        private const val NOTIFICATION_ID = 41
        private const val ACTION_STOP = "com.nimbus.ai.runtime.STOP_ENDPOINT"
        @Volatile var running = false
            private set
        /** Why the last start failed, for the Apps screen; null after a good start. */
        @Volatile var lastStartError: String? = null
            private set

        fun start(context: Context) {
            context.getSharedPreferences("endpoint_settings", Context.MODE_PRIVATE).edit().putBoolean("enabled", true).apply()
            context.startForegroundService(Intent(context, EndpointService::class.java))
        }

        fun stop(context: Context) {
            context.getSharedPreferences("endpoint_settings", Context.MODE_PRIVATE).edit().putBoolean("enabled", false).apply()
            context.startService(Intent(context, EndpointService::class.java).setAction(ACTION_STOP))
        }

        fun enabled(context: Context) = context.getSharedPreferences("endpoint_settings", Context.MODE_PRIVATE).getBoolean("enabled", false)
    }
}

package com.xray.wamcp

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
import android.os.PowerManager
import android.util.Log

/** Foreground service that keeps the MCP HTTP server running. */
class McpService : Service() {
    private var server: McpHttpServer? = null
    private var wakeLock: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            Prefs(this).serverEnabled = false
            stopSelf()
            return START_NOT_STICKY
        }
        startInForeground()
        startServer()
        return START_STICKY
    }

    private fun startServer() {
        if (server != null) return
        val prefs = Prefs(this)
        // Prune messages past the retention period.
        val cutoff = System.currentTimeMillis() - prefs.retentionDays * 86_400_000L
        Thread { MessageStore.get(this).pruneOlderThan(cutoff) }.start()

        val host = if (prefs.bindAll) null else "127.0.0.1"
        try {
            server = McpHttpServer(this, host, prefs.port, prefs.token).also {
                it.start(SOCKET_TIMEOUT_MS, false)
            }
            running = true
            lastError = null
            wakeLock = (getSystemService(Context.POWER_SERVICE) as PowerManager)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "wamcp:server").apply {
                    setReferenceCounted(false); acquire()
                }
        } catch (e: Exception) {
            Log.e(TAG, "Server failed to start", e)
            lastError = "Could not listen on port ${prefs.port}: ${e.message}"
            running = false
            stopSelf()
        }
    }

    private fun startInForeground() {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL, "MCP server", NotificationManager.IMPORTANCE_LOW)
        )
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE
        )
        val stop = PendingIntent.getService(
            this, 1, Intent(this, McpService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE
        )
        val n = Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat)
            .setContentTitle("WhatsApp MCP server running")
            .setContentText("Port ${Prefs(this).port}")
            .setContentIntent(open)
            .setOngoing(true)
            .addAction(Notification.Action.Builder(null, "Stop", stop).build())
            .build()
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(NOTIF_ID, n)
        }
    }

    override fun onDestroy() {
        server?.stop()
        server = null
        running = false
        wakeLock?.let { if (it.isHeld) it.release() }
        super.onDestroy()
    }

    companion object {
        private const val TAG = "McpService"
        private const val CHANNEL = "server"
        private const val NOTIF_ID = 1
        private const val SOCKET_TIMEOUT_MS = 60_000
        const val ACTION_STOP = "com.xray.wamcp.STOP"

        @Volatile var running = false
        @Volatile var lastError: String? = null

        fun start(context: Context) {
            Prefs(context).serverEnabled = true
            context.startForegroundService(Intent(context, McpService::class.java))
        }

        fun stop(context: Context) {
            Prefs(context).serverEnabled = false
            context.stopService(Intent(context, McpService::class.java))
        }
    }
}

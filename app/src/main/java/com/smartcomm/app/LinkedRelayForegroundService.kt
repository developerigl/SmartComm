package com.smartcomm.app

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
import androidx.core.app.NotificationCompat
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

class LinkedRelayForegroundService : Service() {

    companion object {
        private const val CHANNEL_ID = "smartcomm_linked_standby_v276"
        private const val NOTIF_ID = 49276
        private const val IDLE_PING_MS = 15_000L
        private const val ACTIVE_SYNC_MS = 5_000L

        @Volatile
        var isRunning: Boolean = false
            private set

        fun start(context: Context) {
            val appCtx = context.applicationContext
            if (!LinkedDevicesManager.isLinked(appCtx)) return
            val i = Intent(appCtx, LinkedRelayForegroundService::class.java)
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    appCtx.startForegroundService(i)
                } else {
                    appCtx.startService(i)
                }
            } catch (_: Exception) {
            }
        }

        fun stop(context: Context) {
            try {
                context.applicationContext.stopService(Intent(context.applicationContext, LinkedRelayForegroundService::class.java))
            } catch (_: Exception) {
            }
            isRunning = false
        }
    }

    private val scheduler = Executors.newSingleThreadScheduledExecutor()
    private var nextTask: ScheduledFuture<*>? = null
    @Volatile
    private var stopped = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        isRunning = true
        ensureChannel()
        val notif = buildNotif("Away Standby ready • 0 snapshot traffic until accessed")
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(NOTIF_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
            } else {
                startForeground(NOTIF_ID, notif)
            }
        } catch (_: Exception) {
            startForeground(NOTIF_ID, notif)
        }
        scheduleNext(1_500L)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (!LinkedDevicesManager.isLinked(this) || !LinkedDevicesManager.isRemoteStandbyEnabled(this)) {
            stopSelf()
            return START_NOT_STICKY
        }
        return START_STICKY
    }

    private fun scheduleNext(delayMs: Long) {
        if (stopped) return
        try {
            nextTask?.cancel(false)
            nextTask = scheduler.schedule({ runCycle() }, delayMs, TimeUnit.MILLISECONDS)
        } catch (_: Exception) {
        }
    }

    private fun runCycle() {
        if (stopped) return
        val appCtx = applicationContext
        if (!LinkedDevicesManager.isLinked(appCtx) || !LinkedDevicesManager.isRemoteStandbyEnabled(appCtx)) {
            stopSelf()
            return
        }
        var nextDelay = IDLE_PING_MS
        try {
            if (MediaRelayHelper.isDataAvailable(appCtx)) {
                val peerWantsSync = LinkedDevicesManager.pingPeerDemandBlocking(appCtx)
                if (peerWantsSync || LinkedDevicesManager.isOnDemandSessionActive()) {
                    LinkedDevicesManager.performFullSyncBlocking(appCtx)
                    nextDelay = ACTIVE_SYNC_MS
                }
            }
        } catch (_: Exception) {
        }
        scheduleNext(nextDelay)
    }

    override fun onDestroy() {
        stopped = true
        isRunning = false
        try { nextTask?.cancel(true) } catch (_: Exception) {}
        try { scheduler.shutdownNow() } catch (_: Exception) {}
        super.onDestroy()
    }

    private fun ensureChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
            val ch = NotificationChannel(
                CHANNEL_ID,
                "Linked Device Away Standby",
                NotificationManager.IMPORTANCE_MIN
            ).apply {
                setShowBadge(false)
                description = "Wakes remote sync only when your paired phone taps this device"
            }
            nm.createNotificationChannel(ch)
        }
    }

    private fun buildNotif(text: String): Notification {
        val openApp = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_notify_sync_noanim)
            .setContentTitle("SmartComm Away Standby")
            .setContentText(text)
            .setOngoing(true)
            .setSilent(true)
            .setPriority(NotificationCompat.PRIORITY_MIN)
            .setContentIntent(openApp)
            .build()
    }
}

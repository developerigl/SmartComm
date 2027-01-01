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
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import androidx.core.app.NotificationCompat
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Optional Live Relay Mode (5-second fast two-phone sync).
 * Strictly compliant with Android 15/16 foreground service timeout rules via onTimeout().
 */
class LinkedRelayForegroundService : Service() {

    companion object {
        private const val CHANNEL_ID = "smartcomm_live_relay_channel"
        private const val NOTIF_ID = 47290
        private const val ACTION_STOP = "com.smartcomm.app.STOP_LIVE_RELAY"
        private const val POLL_INTERVAL_MS = 5_000L

        @Volatile
        var isRunning: Boolean = false
            private set

        fun start(context: Context) {
            val appCtx = context.applicationContext
            if (!LinkedDevicesManager.isLinked(appCtx)) return
            val i = Intent(appCtx, LinkedRelayForegroundService::class.java)
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) appCtx.startForegroundService(i)
                else appCtx.startService(i)
            } catch (_: Exception) {
            }
        }

        fun stop(context: Context) {
            try { context.applicationContext.stopService(Intent(context.applicationContext, LinkedRelayForegroundService::class.java)) } catch (_: Exception) {}
        }
    }

    private val handler = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor()
    private val syncInFlight = AtomicBoolean(false)

    private val pollRunnable = object : Runnable {
        override fun run() {
            if (!isRunning) return
            if (!LinkedDevicesManager.isLinked(applicationContext) || !LinkedDevicesManager.isLiveRelayEnabled(applicationContext)) {
                stopSelf()
                return
            }
            if (MediaRelayHelper.isDataAvailable(applicationContext) && syncInFlight.compareAndSet(false, true)) {
                worker.execute {
                    try { LinkedDevicesManager.performFullSyncBlocking(applicationContext) } catch (_: Exception) {}
                    finally { syncInFlight.set(false) }
                }
            }
            handler.postDelayed(this, POLL_INTERVAL_MS)
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            LinkedDevicesManager.setLiveRelayEnabled(applicationContext, false)
            stopSelf()
            return START_NOT_STICKY
        }
        if (!LinkedDevicesManager.isLinked(applicationContext)) {
            stopSelf()
            return START_NOT_STICKY
        }

        val notif = buildNotification()
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(NOTIF_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
            } else {
                startForeground(NOTIF_ID, notif)
            }
        } catch (_: Exception) {
            stopSelf()
            return START_NOT_STICKY
        }

        isRunning = true
        handler.removeCallbacks(pollRunnable)
        handler.post(pollRunnable)
        return START_STICKY
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        isRunning = false
        handler.removeCallbacks(pollRunnable)
        LinkedDevicesManager.schedulePeriodicSync(applicationContext)
        stopSelf()
    }

    override fun onDestroy() {
        isRunning = false
        handler.removeCallbacks(pollRunnable)
        try { worker.shutdownNow() } catch (_: Exception) {}
        super.onDestroy()
    }

    private fun buildNotification(): Notification {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "Dual Profiles Live Relay", NotificationManager.IMPORTANCE_LOW).apply {
                    description = "Keeps linked phone SMS and delivery receipts synced within seconds"
                    setShowBadge(false)
                }
            )
        }
        val openPi = PendingIntent.getActivity(
            this, 47291,
            Intent(this, MainActivity::class.java).apply { flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val stopPi = PendingIntent.getService(
            this, 47292,
            Intent(this, LinkedRelayForegroundService::class.java).apply { action = ACTION_STOP },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val peerName = LinkedDevicesManager.getRemoteLabel(this)
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_notify_sync)
            .setContentTitle("SmartComm Live Relay Active")
            .setContentText("Instant SMS sync with $peerName")
            .setOngoing(true)
            .setSilent(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setContentIntent(openPi)
            .addAction(0, "Pause Relay", stopPi)
            .build()
    }
}

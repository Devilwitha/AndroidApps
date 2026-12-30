package com.bollshii.droidlink

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat

/**
 * Keeps "PC steuern" alive while the viewer is not on screen, so the PC's sound plays on (notification with
 * "Trennen"). Started with every connection, stopped when it ends.
 */
class DeskService : Service() {
    companion object {
        private const val CHANNEL = "desk"
        private const val NOTIFICATION_ID = 9
        private const val ACTION_DISCONNECT = "com.bollshii.droidlink.DESK_DISCONNECT"
        private const val ACTION_UPDATE = "com.bollshii.droidlink.DESK_UPDATE"

        @Volatile
        var running = false
            private set

        fun start(ctx: Context) {
            runCatching { ContextCompat.startForegroundService(ctx, Intent(ctx, DeskService::class.java)) }
        }

        fun stop(ctx: Context) {
            ctx.stopService(Intent(ctx, DeskService::class.java))
        }

        fun update(ctx: Context) {
            if (running) runCatching { ctx.startService(Intent(ctx, DeskService::class.java).setAction(ACTION_UPDATE)) }
        }
    }

    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    @SuppressLint("WakelockTimeout")
    override fun onCreate() {
        super.onCreate()
        getSystemService(NotificationManager::class.java)
            .createNotificationChannel(NotificationChannel(CHANNEL, "PC steuern", NotificationManager.IMPORTANCE_LOW))
        val n = notification()
        if (Build.VERSION.SDK_INT >= 29) startForeground(NOTIFICATION_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
        else startForeground(NOTIFICATION_ID, n)
        running = true
        // Screen off with the sound on: the connection must keep receiving.
        wakeLock = getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "DroidLink:desk").apply {
            setReferenceCounted(false)
            acquire()
        }
        @Suppress("DEPRECATION")
        wifiLock = getSystemService(WifiManager::class.java).createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "DroidLink:desk").apply {
            setReferenceCounted(false)
            acquire()
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_DISCONNECT -> {
                Desk.disconnect(this, DeskStore.lockOnExit(this))
                stopSelf()
                return START_NOT_STICKY
            }
            else -> runCatching { getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, notification()) }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        running = false
        wakeLock?.release()
        wifiLock?.release()
        super.onDestroy()
    }

    private fun notification(): Notification {
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, DeskActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP), PendingIntent.FLAG_IMMUTABLE,
        )
        val disconnect = PendingIntent.getService(
            this, 1, Intent(this, DeskService::class.java).setAction(ACTION_DISCONNECT), PendingIntent.FLAG_IMMUTABLE,
        )
        val name = Desk.target?.name ?: "PC"
        val text = when (Desk.state) {
            Desk.State.CONNECTED -> if (Desk.codec != DeskProtocol.CODEC_OFF) "Verbunden – der Ton des PCs läuft hier" else "Verbunden"
            Desk.State.ERROR -> Desk.error
            else -> "Verbinde …"
        }
        return NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle("PC steuern: $name")
            .setContentText(text)
            .setContentIntent(open)
            .addAction(0, "Trennen", disconnect)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .build()
    }
}

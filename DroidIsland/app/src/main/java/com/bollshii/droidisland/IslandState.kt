package com.bollshii.droidisland

import android.app.PendingIntent
import android.content.Context
import android.content.SharedPreferences
import android.graphics.Bitmap
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow

/** User settings of the island. */
data class IslandConfig(
    val showIdle: Boolean = true,
    val idleWidth: Int = 110,
    val idleHeight: Int = 34,
    val offsetX: Int = 0,
    val offsetY: Int = 0,
    val alertSeconds: Int = 4,
    val notifications: Boolean = true,
    val media: Boolean = true,
    val charging: Boolean = true,
    val ringer: Boolean = true,
    val hideLandscape: Boolean = true,
)

object IslandSettings {
    private var prefs: SharedPreferences? = null
    val config = MutableStateFlow(IslandConfig())

    fun init(ctx: Context) {
        if (prefs != null) return
        val p = ctx.applicationContext.getSharedPreferences("island", Context.MODE_PRIVATE)
        prefs = p
        val d = IslandConfig()
        config.value = IslandConfig(
            showIdle = p.getBoolean("showIdle", d.showIdle),
            idleWidth = p.getInt("idleWidth", d.idleWidth),
            idleHeight = p.getInt("idleHeight", d.idleHeight),
            offsetX = p.getInt("offsetX", d.offsetX),
            offsetY = p.getInt("offsetY", d.offsetY),
            alertSeconds = p.getInt("alertSeconds", d.alertSeconds),
            notifications = p.getBoolean("notifications", d.notifications),
            media = p.getBoolean("media", d.media),
            charging = p.getBoolean("charging", d.charging),
            ringer = p.getBoolean("ringer", d.ringer),
            hideLandscape = p.getBoolean("hideLandscape", d.hideLandscape),
        )
    }

    fun update(block: (IslandConfig) -> IslandConfig) {
        val c = block(config.value)
        config.value = c
        prefs?.edit()
            ?.putBoolean("showIdle", c.showIdle)
            ?.putInt("idleWidth", c.idleWidth)
            ?.putInt("idleHeight", c.idleHeight)
            ?.putInt("offsetX", c.offsetX)
            ?.putInt("offsetY", c.offsetY)
            ?.putInt("alertSeconds", c.alertSeconds)
            ?.putBoolean("notifications", c.notifications)
            ?.putBoolean("media", c.media)
            ?.putBoolean("charging", c.charging)
            ?.putBoolean("ringer", c.ringer)
            ?.putBoolean("hideLandscape", c.hideLandscape)
            ?.apply()
    }
}

data class MediaInfo(
    val title: String,
    val artist: String,
    val art: Bitmap?,
    val playing: Boolean,
    val packageName: String,
    val durationMs: Long,
    val positionMs: Long,
    val positionUpdateTime: Long,
    val speed: Float,
)

interface MediaControls {
    fun playPause()
    fun next()
    fun previous()
}

/** Short events the island animates in, one after the other. */
sealed interface Alert {
    val durationMs: Long
}

data class NotificationAlert(
    val appName: String,
    val title: String,
    val text: String,
    val icon: Bitmap?,
    val intent: PendingIntent?,
    override val durationMs: Long,
) : Alert

data class ChargingAlert(val level: Int, val charging: Boolean, override val durationMs: Long = 2600) : Alert

data class RingerAlert(val silent: Boolean, val vibrate: Boolean, override val durationMs: Long = 2000) : Alert

/** In-process bus between the notification listener, the overlay service and the settings screen. */
object IslandBus {
    val media = MutableStateFlow<MediaInfo?>(null)
    val alerts = MutableSharedFlow<Alert>(extraBufferCapacity = 16)
    val expandMediaRequests = MutableSharedFlow<Unit>(extraBufferCapacity = 1)

    @Volatile
    var controls: MediaControls? = null

    @Volatile
    var serviceRunning = false
}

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
    /** Position on a large screen (inner display of a Fold, tablet) – the camera sits elsewhere there. */
    val offsetXLarge: Int = 0,
    val offsetYLarge: Int = 0,
    val alertSeconds: Int = 4,
    val notifications: Boolean = true,
    val media: Boolean = true,
    val charging: Boolean = true,
    val ringer: Boolean = true,
    val hideLandscape: Boolean = true,
    /** Maximum width of the large views (notification, music) in dp. */
    val wideMaxWidth: Int = 440,
    /** Height of the large notification view. */
    val notifHeight: Int = 80,
    /** Height of the large music view. */
    val mediaHeight: Int = 196,
    /** Corner radius of the large views. */
    val wideCorner: Int = 42,
    /** How long the large music view stays open without touching it. */
    val mediaExpandSeconds: Int = 8,
    /** Animation when a foldable is opened or closed. */
    val foldAnimation: Boolean = true,
    /** Wait after the screen switch before the transition runs (Samsung's own switch comes first). */
    val foldDelayMs: Int = 350,
    /** Length of the fold transition. */
    val foldDurationMs: Int = 1200,
    /** Live hinge angle from Samsung's fold wallpaper: 0 = off, 1 = helper started over ADB, 2 = root (see Hinge). */
    val hingeMode: Int = 0,
    /** Look of the fold transition: [FOLD_STYLE_GLASS] (like Duo Fold Live, needs the live hinge) or [FOLD_STYLE_VEIL]. */
    val foldStyle: Int = FOLD_STYLE_GLASS,
)

const val FOLD_STYLE_VEIL = 0
const val FOLD_STYLE_GLASS = 1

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
            offsetXLarge = p.getInt("offsetXLarge", d.offsetXLarge),
            offsetYLarge = p.getInt("offsetYLarge", d.offsetYLarge),
            alertSeconds = p.getInt("alertSeconds", d.alertSeconds),
            notifications = p.getBoolean("notifications", d.notifications),
            media = p.getBoolean("media", d.media),
            charging = p.getBoolean("charging", d.charging),
            ringer = p.getBoolean("ringer", d.ringer),
            hideLandscape = p.getBoolean("hideLandscape", d.hideLandscape),
            foldAnimation = p.getBoolean("foldAnimation", d.foldAnimation),
            wideMaxWidth = p.getInt("wideMaxWidth", d.wideMaxWidth),
            notifHeight = p.getInt("notifHeight", d.notifHeight),
            mediaHeight = p.getInt("mediaHeight", d.mediaHeight),
            wideCorner = p.getInt("wideCorner", d.wideCorner),
            mediaExpandSeconds = p.getInt("mediaExpandSeconds", d.mediaExpandSeconds),
            foldDelayMs = p.getInt("foldDelayMs", d.foldDelayMs),
            foldDurationMs = p.getInt("foldDurationMs", d.foldDurationMs),
            hingeMode = p.getInt("hingeMode", d.hingeMode),
            foldStyle = p.getInt("foldStyle", d.foldStyle),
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
            ?.putInt("offsetXLarge", c.offsetXLarge)
            ?.putInt("offsetYLarge", c.offsetYLarge)
            ?.putInt("alertSeconds", c.alertSeconds)
            ?.putBoolean("notifications", c.notifications)
            ?.putBoolean("media", c.media)
            ?.putBoolean("charging", c.charging)
            ?.putBoolean("ringer", c.ringer)
            ?.putBoolean("hideLandscape", c.hideLandscape)
            ?.putBoolean("foldAnimation", c.foldAnimation)
            ?.putInt("wideMaxWidth", c.wideMaxWidth)
            ?.putInt("notifHeight", c.notifHeight)
            ?.putInt("mediaHeight", c.mediaHeight)
            ?.putInt("wideCorner", c.wideCorner)
            ?.putInt("mediaExpandSeconds", c.mediaExpandSeconds)
            ?.putInt("foldDelayMs", c.foldDelayMs)
            ?.putInt("foldDurationMs", c.foldDurationMs)
            ?.putInt("hingeMode", c.hingeMode)
            ?.putInt("foldStyle", c.foldStyle)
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

/** Large screen = inner display of an opened Fold (or a tablet): smallest side at least 600 dp. */
fun isLargeScreen(widthPx: Int, heightPx: Int, density: Float): Boolean =
    minOf(widthPx, heightPx) / density >= 600f

/** In-process bus between the notification listener, the overlay service and the settings screen. */
object IslandBus {
    val media = MutableStateFlow<MediaInfo?>(null)
    val alerts = MutableSharedFlow<Alert>(extraBufferCapacity = 16)
    val expandMediaRequests = MutableSharedFlow<Unit>(extraBufferCapacity = 1)

    /** Fold transition progress: 0 = just switched screens, 1 = settled on the camera. */
    val travel = MutableStateFlow(1f)

    /** Demo of the fold transition for phones without a hinge: (unfold?, slow-motion factor). */
    val foldDemo = MutableSharedFlow<Pair<Boolean, Float>>(extraBufferCapacity = 1)

    /** Diagnosis for the settings screen: which screen is on, hinge angle, last detected fold. */
    val screenInfo = MutableStateFlow("")
    val foldInfo = MutableStateFlow("")

    /** State of the live hinge (helper connection, current angle). */
    val hingeInfo = MutableStateFlow("")

    /** Duo Fold Live is active and draws the fold transition (DroidIsland then only moves the island). */
    val duoActive = MutableStateFlow(false)

    @Volatile
    var controls: MediaControls? = null

    @Volatile
    var serviceRunning = false
}

package com.bollshii.droidisland

import android.accessibilityservice.AccessibilityService
import android.animation.ValueAnimator
import android.app.ActivityOptions
import android.app.WallpaperManager
import android.graphics.Bitmap
import android.view.Surface
import com.bollshii.droidisland.glass.GlassOverlay
import java.util.concurrent.Executors
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.res.Configuration
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.view.Display
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import android.util.DisplayMetrics
import android.hardware.SensorManager
import android.hardware.SensorEventListener
import android.hardware.SensorEvent
import android.hardware.Sensor
import android.media.AudioManager
import android.os.BatteryManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import android.view.View
import android.view.Gravity
import android.view.MotionEvent
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.animation.LinearInterpolator
import android.view.animation.OvershootInterpolator
import androidx.core.animation.doOnEnd
import androidx.compose.ui.platform.ComposeView
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.savedstate.SavedStateRegistry
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import com.bollshii.droidisland.hinge.Hinge
import com.bollshii.droidisland.hinge.HingeLink
import com.bollshii.droidisland.ui.IslandRoot
import kotlin.math.abs
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * Draws the island as an accessibility overlay at the top of the screen, around the front camera.
 * Android starts this service by itself and keeps it running (also after a reboot).
 */
class IslandAccessibilityService : AccessibilityService() {

    private lateinit var wm: WindowManager
    private var view: ComposeView? = null
    private var owner: OverlayOwner? = null
    private val scope = MainScope()
    private lateinit var controller: IslandController
    private var veil: FoldVeil? = null
    private val main = Handler(Looper.getMainLooper())

    /** Whether the island is on a large screen (opened Fold); null until first measured. */
    private var large: Boolean? = null

    // On a Galaxy Z Fold, opening or closing switches the display panel; the display changes size.
    private val displayListener = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(displayId: Int) {}
        override fun onDisplayRemoved(displayId: Int) {}
        override fun onDisplayChanged(displayId: Int) {
            if (displayId == Display.DEFAULT_DISPLAY) updatePosition()
        }
    }

    // Second signal: the hinge sensor. Re-check the panel while the phone is being opened or closed,
    // in case the display callback comes late or not at all.
    private var hingeAngle: Float? = null
    private val hingeListener = object : SensorEventListener {
        override fun onSensorChanged(event: SensorEvent) {
            hingeAngle = event.values.firstOrNull()
            val (w, h) = realSize()
            if (w != screenWidth || h != screenHeight) updatePosition() else publishScreenInfo()
        }

        override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}
    }

    private val params = WindowManager.LayoutParams(
        WindowManager.LayoutParams.WRAP_CONTENT,
        WindowManager.LayoutParams.WRAP_CONTENT,
        WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
            WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
            WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH or
            // Windows added from a service are software-rendered unless asked otherwise.
            WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
        PixelFormat.TRANSLUCENT,
    ).apply {
        gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
        layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
        title = "DroidIsland"
    }

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val cfg = IslandSettings.config.value
            when (intent.action) {
                Intent.ACTION_POWER_CONNECTED, Intent.ACTION_POWER_DISCONNECTED -> if (cfg.charging) {
                    IslandBus.alerts.tryEmit(ChargingAlert(batteryLevel(), intent.action == Intent.ACTION_POWER_CONNECTED))
                }
                AudioManager.RINGER_MODE_CHANGED_ACTION -> if (cfg.ringer) {
                    val mode = intent.getIntExtra(AudioManager.EXTRA_RINGER_MODE, AudioManager.RINGER_MODE_NORMAL)
                    IslandBus.alerts.tryEmit(
                        RingerAlert(silent = mode != AudioManager.RINGER_MODE_NORMAL, vibrate = mode == AudioManager.RINGER_MODE_VIBRATE)
                    )
                }
                Demo.ACTION -> Demo.trigger(this@IslandAccessibilityService, intent.getStringExtra("type") ?: "notification")
                Hinge.ACTION_SET_MODE -> {
                    val m = intent.getIntExtra("mode", -1)
                    if (m == Hinge.MODE_OFF || m == Hinge.MODE_ADB) IslandSettings.update { it.copy(hingeMode = m) }
                }
            }
        }
    }

    private fun batteryLevel(): Int =
        getSystemService(BatteryManager::class.java).getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)

    override fun onServiceConnected() {
        IslandSettings.init(this)
        wm = getSystemService(WindowManager::class.java)
        controller = IslandController(scope, ::openIntent)
        veil = FoldVeil(this, wm)
        if (Build.VERSION.SDK_INT >= 33) glass = GlassOverlay(this, wm)
        attach()
        scope.launch {
            IslandSettings.config.collect {
                updatePosition()
                syncHinge()
            }
        }
        scope.launch {
            IslandBus.foldDemo.collect { (opened, slow) ->
                // Pretend the camera was a third of the screen to the side.
                val side = (if (opened) -1 else 1) * screenWidth * 0.3f
                if (glassStyle()) {
                    glassDemo(opened, slow, anchorX + side)
                    return@collect
                }
                if (opened) veil?.play((950 * slow).toLong())
                startTravel(anchorX + side, anchorY.toFloat(), (900 * slow).toLong())
            }
        }
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_POWER_CONNECTED)
            addAction(Intent.ACTION_POWER_DISCONNECTED)
            addAction(AudioManager.RINGER_MODE_CHANGED_ACTION)
            addAction(Demo.ACTION)
            addAction(Hinge.ACTION_SET_MODE)
        }
        ContextCompat.registerReceiver(this, receiver, filter, ContextCompat.RECEIVER_EXPORTED)
        getSystemService(DisplayManager::class.java).registerDisplayListener(displayListener, main)
        getSystemService(SensorManager::class.java)?.let { sm ->
            sm.getDefaultSensor(Sensor.TYPE_HINGE_ANGLE)?.let { sm.registerListener(hingeListener, it, SensorManager.SENSOR_DELAY_NORMAL, main) }
        }
        IslandBus.serviceRunning = true
    }

    private fun attach() {
        val o = OverlayOwner().also { it.start() }
        owner = o
        val v = ComposeView(this).apply {
            setViewTreeLifecycleOwner(o)
            setViewTreeSavedStateRegistryOwner(o)
            setContent { IslandRoot(controller, ::onIslandWidth) }
            setOnTouchListener { _, e ->
                if (e.action == MotionEvent.ACTION_OUTSIDE) controller.collapse()
                false
            }
        }
        view = v
        wm.addView(v, params)
    }

    private fun panel(): Display? = getSystemService(DisplayManager::class.java).getDisplay(Display.DEFAULT_DISPLAY)

    /**
     * Size of the panel that is on right now, read from the display itself. The service's own window
     * metrics follow its configuration, which on a Fold is updated only some time after the switch.
     */
    private fun realSize(): Pair<Int, Int> {
        val m = DisplayMetrics()
        @Suppress("DEPRECATION")
        panel()?.getRealMetrics(m)
        if (m.widthPixels > 0 && m.heightPixels > 0) return m.widthPixels to m.heightPixels
        val b = wm.currentWindowMetrics.bounds
        return b.width() to b.height()
    }

    private fun publishScreenInfo() {
        val density = resources.displayMetrics.density
        val minDp = (minOf(screenWidth, screenHeight) / density).toInt()
        val screen = if (large == true) "innen (groß)" else "außen"
        val angle = if (liveFresh()) liveAngle else hingeAngle
        val hinge = angle?.let { " · Scharnier ${it.toInt()}°" + if (liveFresh()) " (live)" else "" } ?: ""
        IslandBus.screenInfo.value = "Bildschirm jetzt: $screen, $minDp dp$hinge"
    }

    private fun updatePosition() {
        val v = view ?: return
        val cfg = IslandSettings.config.value
        val metrics = wm.currentWindowMetrics
        val density = resources.displayMetrics.density
        val (screenW, screenH) = realSize()
        val isLarge = isLargeScreen(screenW, screenH, density)
        val wasLarge = large
        large = isLarge
        // Where the island is right now (before the switch), to glide from there.
        val prevW = screenWidth
        val prevX = travelX ?: params.x.toFloat()
        val prevY = travelY ?: params.y.toFloat()
        val idleH = cfg.idleHeight * density
        val cutout = (panel()?.cutout ?: metrics.windowInsets.displayCutout)?.boundingRectTop?.takeIf { !it.isEmpty }
        val baseX: Int
        val baseY: Int
        if (cutout != null && cutout.width() < screenW / 2) {
            // Center the pill on the front camera.
            baseX = cutout.centerX() - screenW / 2
            baseY = (cutout.centerY() - idleH / 2).toInt()
        } else {
            val sbId = resources.getIdentifier("status_bar_height", "dimen", "android")
            val sb = if (sbId > 0) resources.getDimensionPixelSize(sbId) else (24 * density).toInt()
            baseX = 0
            baseY = ((sb - idleH) / 2).toInt()
        }
        val offX = if (isLarge) cfg.offsetXLarge else cfg.offsetX
        val offY = if (isLarge) cfg.offsetYLarge else cfg.offsetY
        anchorX = baseX + (offX * density).toInt()
        screenWidth = screenW
        screenHeight = screenH
        anchorY = maxOf(0, baseY + (offY * density).toInt())
        if (wasLarge != null && wasLarge != isLarge) {
            removeAnchor() // re-attached on the next poll, on the new panel
            if (liveFresh()) switchAngle = liveAngle.coerceIn(20f, OPEN_ANGLE - 20f)
            if (liveOpening || liveClosing) endLive()
            refreshDuo()
            val glassTook = glassOnSwitch(isLarge)
            foldCount++
            val time = SimpleDateFormat("HH:mm:ss", Locale.GERMANY).format(Date())
            val what = if (isLarge) "aufgeklappt" else "zugeklappt"
            val animate = prevW > 0 && shouldAnimateFold(opened = isLarge)
            val note = when {
                animate && duoActive -> " (Duo Fold Live übernimmt die Animation)"
                animate && glassTook -> " (Glas)"
                animate -> ""
                !cfg.foldAnimation -> " (Animation ist aus)"
                else -> " (Bildschirm aus, ohne Animation)"
            }
            IslandBus.foldInfo.value = "Zuletzt erkannt: $what um $time$note · $foldCount× seit Start"
            if (animate && duoActive) {
                // Duo Fold Live draws the transition; the island only glides to the new camera.
                startTravel(prevX * screenW / prevW, prevY, cfg.foldDurationMs.toLong() * 3 / 4, cfg.foldDelayMs.toLong())
            } else if (animate && isLarge && liveFresh() && liveAngle < OPEN_ANGLE - 6) {
                // Live: the hinge is still opening - glass or veil and the island follow the angle from here.
                startLiveOpening(prevX * screenW / prevW, prevY, withVeil = !glassTook)
            } else if (animate && glassTook) {
                startTravel(prevX * screenW / prevW, prevY, cfg.foldDurationMs.toLong() * 3 / 4, cfg.foldDelayMs.toLong())
            } else if (animate) {
                // Samsung switches the panels with its own short transition first; start after it.
                val delay = cfg.foldDelayMs.toLong()
                val duration = cfg.foldDurationMs.toLong()
                if (isLarge) veil?.play(duration, delay) // screen content flows in from the hinge
                // Same relative spot on the new screen (the outer camera is centered), then glide to the new camera.
                startTravel(prevX * screenW / prevW, prevY, duration * 3 / 4, delay)
            }
        }
        publishScreenInfo()
        if (travel?.isRunning != true) {
            params.x = clampX(lastWidth)
            params.y = anchorY
        }
        val landscape = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        v.visibility = if (landscape && cfg.hideLandscape) android.view.View.GONE else android.view.View.VISIBLE
        try {
            wm.updateViewLayout(v, params)
        } catch (_: Exception) {
        }
    }

    private fun shouldAnimateFold(opened: Boolean): Boolean {
        if (!IslandSettings.config.value.foldAnimation) return false
        // Closing usually turns the screen off - no point animating into the dark.
        return opened || getSystemService(PowerManager::class.java).isInteractive
    }

    /**
     * Fold opened/closed: the island glides fluidly from where the old screen's camera was to the new
     * camera - translucent at first, stretched like a drop while moving (see IslandRoot), then solid.
     */
    private fun startTravel(fromX: Float, fromY: Float, durationMs: Long = 900, delayMs: Long = 120) {
        travel?.cancel()
        travelX = fromX
        travelY = fromY
        IslandBus.travel.value = 0f
        applyTravel()
        val ease = OvershootInterpolator(0.9f)
        travel = ValueAnimator.ofFloat(0f, 1f).apply {
            startDelay = delayMs // the new screen is just turning on
            duration = durationMs
            interpolator = LinearInterpolator()
            addUpdateListener { a ->
                val t = a.animatedValue as Float
                val e = ease.getInterpolation(t)
                travelX = fromX + (anchorX - fromX) * e
                travelY = fromY + (anchorY - fromY) * e
                IslandBus.travel.value = t
                applyTravel()
            }
            doOnEnd {
                travelX = null
                travelY = null
                IslandBus.travel.value = 1f
                applyTravel()
            }
            start()
        }
    }

    private fun applyTravel() {
        val v = view ?: return
        params.x = clampX(lastWidth)
        params.y = maxOf(0, (travelY ?: anchorY.toFloat()).toInt())
        try {
            wm.updateViewLayout(v, params)
        } catch (_: Exception) {
        }
    }

    /** Horizontal center of the pill relative to the screen center: on the camera, but never off screen. */
    private var anchorX = 0
    private var anchorY = 0
    private var screenWidth = 0
    private var screenHeight = 0
    private var lastWidth = 0
    private var foldCount = 0
    private var travel: ValueAnimator? = null
    private var travelX: Float? = null
    private var travelY: Float? = null

    private fun clampX(width: Int): Int {
        val center = travelX?.toInt() ?: anchorX
        if (screenWidth == 0) return center
        val margin = (8 * resources.displayMetrics.density).toInt()
        val range = ((screenWidth - width) / 2 - margin).coerceAtLeast(0)
        return center.coerceIn(-range, range)
    }

    /** Called by the island on every size change (also during the spring animation). */
    private fun onIslandWidth(width: Int) {
        lastWidth = width
        val v = view ?: return
        val x = clampX(width)
        if (x != params.x) {
            params.x = x
            try {
                wm.updateViewLayout(v, params)
            } catch (_: Exception) {
            }
        }
    }

    // ------------------------------------------------------------------ live hinge (Samsung fold wallpaper)

    private var hinge: HingeLink? = null

    /** 1x1 invisible window that shows the wallpaper; wallpaper commands are only accepted from such a window. */
    private var anchor: View? = null
    private var anchorAt = 0L
    private var anchorAppOverlay = false

    private var liveAngle = Float.NaN
    private var liveAt = 0L
    private var liveChangedAt = 0L
    private var liveSamples = 0
    private var liveInfoAt = 0L

    /** Angle at which Samsung switches the panels; learned from the last switch. */
    private var switchAngle = 90f
    private var liveOpening = false
    private var liveClosing = false
    private var liveStart = 0f
    private var liveFromX = 0f
    private var liveFromY = 0f
    private var liveAnim: ValueAnimator? = null
    private var liveVeil = true
    private var livePos = 0f

    private fun liveFresh() = !liveAngle.isNaN() && SystemClock.uptimeMillis() - liveAt < 600

    private fun syncHinge() {
        val mode = IslandSettings.config.value.hingeMode
        if (mode == Hinge.MODE_OFF) {
            if (hinge != null) {
                hinge?.stop()
                hinge = null
                main.removeCallbacks(hingePoll)
                removeAnchor()
                liveAngle = Float.NaN
                IslandBus.hingeInfo.value = ""
            }
            return
        }
        if (hinge == null) {
            hinge = HingeLink(this, main, ::onHingeAngle).also { it.start() }
            main.post(hingePoll)
        }
    }

    private val hingePoll = object : Runnable {
        override fun run() {
            val link = hinge ?: return
            val now = SystemClock.uptimeMillis()
            val on = getSystemService(PowerManager::class.java).isInteractive
            if (link.connected && on) {
                ensureAnchor()
                anchor?.windowToken?.let { t ->
                    try {
                        WallpaperManager.getInstance(this@IslandAccessibilityService).sendWallpaperCommand(t, Hinge.ACTION, 0, 0, 0, null)
                    } catch (_: Exception) {
                    }
                }
                // No answer from the wallpaper: try the other window type (if allowed) before giving up.
                if (now - anchorAt > 4000 && now - liveAt > 4000 && Settings.canDrawOverlays(this@IslandAccessibilityService)) {
                    anchorAppOverlay = !anchorAppOverlay
                    removeAnchor()
                }
            } else if (!on) {
                removeAnchor()
                if (glassPhase != GlassPhase.IDLE) glassEnd(0)
            }
            if (now - duoCheckedAt > 3000) refreshDuo()
            if (now - liveInfoAt > 500) {
                liveInfoAt = now
                IslandBus.hingeInfo.value = when {
                    !link.connected -> "Helfer: ${link.state}"
                    !on -> "Helfer ${link.state} · Bildschirm aus"
                    liveFresh() -> "Helfer ${link.state} · Scharnier ${liveAngle.toInt()}° · ${liveSamples * 2}/s"
                    else -> "Helfer ${link.state}, aber keine Winkel – ist Samsungs interaktiver Fold-Hintergrund aktiv?"
                }
                liveSamples = 0
            }
            // Fast while the hinge moves, slow while it rests.
            val moving = liveOpening || liveClosing || now - liveChangedAt < 1500
            main.postDelayed(this, if (moving) 16L else 200L)
        }
    }

    private fun ensureAnchor() {
        if (anchor != null) return
        val type = if (anchorAppOverlay && Settings.canDrawOverlays(this)) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY
        }
        val p = WindowManager.LayoutParams(
            1, 1, type,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_SHOW_WALLPAPER,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            title = "DroidIsland hinge"
        }
        val v = View(this)
        try {
            wm.addView(v, p)
            anchor = v
            anchorAt = SystemClock.uptimeMillis()
        } catch (_: Exception) {
        }
    }

    private fun removeAnchor() {
        anchor?.let {
            try {
                wm.removeView(it)
            } catch (_: Exception) {
            }
        }
        anchor = null
    }

    private fun onHingeAngle(a: Float) {
        val now = SystemClock.uptimeMillis()
        val prev = liveAngle
        if (prev.isNaN() || abs(a - prev) >= 0.5f) liveChangedAt = now
        liveAngle = a
        liveAt = now
        liveSamples++
        if (glassAngle(prev, a)) return
        if (liveAnim?.isRunning == true) return
        val cfg = IslandSettings.config.value
        when {
            liveOpening -> {
                val p = ((a - liveStart) / (OPEN_ANGLE - liveStart)).coerceIn(0f, 1f)
                applyLive(maxOf(p, livePos)) // never flows backwards
                if (p >= 1f) finishLive()
            }
            liveClosing -> {
                if (a >= OPEN_ANGLE - 2) finishLive()
                else applyLive(((a - switchAngle) / (CLOSE_START - switchAngle)).coerceIn(0f, 1f))
            }
            // Inner screen on, hinge starts closing: the opened side darkens towards the hinge.
            large == true && cfg.foldAnimation && !duoActive && !prev.isNaN() && prev >= CLOSE_START && a < CLOSE_START &&
                a > switchAngle + 5 && getSystemService(PowerManager::class.java).isInteractive -> {
                liveClosing = true
                veil?.show(((a - switchAngle) / (CLOSE_START - switchAngle)).coerceIn(0f, 1f))
                main.removeCallbacks(liveWatch)
                main.postDelayed(liveWatch, 150)
            }
        }
    }

    private fun startLiveOpening(fromX: Float, fromY: Float, withVeil: Boolean = true) {
        travel?.cancel()
        liveAnim?.cancel()
        liveOpening = true
        liveClosing = false
        liveVeil = withVeil
        liveStart = minOf(liveAngle, OPEN_ANGLE - 10)
        liveFromX = fromX
        liveFromY = fromY
        if (withVeil) veil?.show(0f)
        livePos = 0f
        applyLive(0f)
        main.removeCallbacks(liveWatch)
        main.postDelayed(liveWatch, 150)
    }

    /** Island glides with the hinge from the old camera spot to the new one; the veil clears with it. */
    private fun applyLive(p: Float) {
        livePos = p
        if (glassPhase == GlassPhase.INNER_OPEN) glass?.angle(liveStart + (OPEN_ANGLE - liveStart) * p)
        if (liveVeil) veil?.progress = p
        if (!liveOpening) return
        val e = 1f - (1f - p) * (1f - p)
        travelX = liveFromX + (anchorX - liveFromX) * e
        travelY = liveFromY + (anchorY - liveFromY) * e
        IslandBus.travel.value = p
        applyTravel()
    }

    /** Hinge held still (or no more angles): finish the opening, or clear the screen again when closing stopped. */
    private val liveWatch = object : Runnable {
        override fun run() {
            if (!liveOpening && !liveClosing) return
            val now = SystemClock.uptimeMillis()
            val idle = now - liveChangedAt
            val stale = now - liveAt
            if (liveOpening && (idle > 700 || stale > 700)) finishLive()
            else if (liveClosing && (idle > 1000 || stale > 700)) finishLive() // e.g. Flex mode: keep the screen clear
            else main.postDelayed(this, 150)
        }
    }

    private fun finishLive() {
        main.removeCallbacks(liveWatch)
        liveAnim?.cancel()
        val from = if (liveVeil) veil?.progress ?: 1f else livePos
        liveAnim = ValueAnimator.ofFloat(from, 1f).apply {
            duration = (450 * (1f - from)).toLong().coerceAtLeast(120)
            addUpdateListener { applyLive(it.animatedValue as Float) }
            doOnEnd { endLive() }
            start()
        }
    }

    private fun endLive() {
        main.removeCallbacks(liveWatch)
        liveAnim?.let {
            liveAnim = null
            it.cancel()
        }
        val wasOpening = liveOpening
        liveOpening = false
        liveClosing = false
        liveVeil = true
        veil?.stop()
        if (glassPhase == GlassPhase.INNER_OPEN) glassEnd(0)
        if (wasOpening) {
            travelX = null
            travelY = null
            IslandBus.travel.value = 1f
            applyTravel()
        }
    }

    // ------------------------------------------------------------------ glass transition (style of Duo Fold Live)

    private var glass: GlassOverlay? = null

    private enum class GlassPhase { IDLE, CAPTURE_COVER, COVER, INNER_OPEN, CAPTURE_INNER, INNER_CLOSE }

    private var glassPhase = GlassPhase.IDLE
    private var glassPhaseAt = 0L
    private var coverShot: Bitmap? = null
    private var coverShotAt = 0L
    private val shotExecutor = Executors.newSingleThreadExecutor()

    /** Duo Fold Live is installed and its accessibility service is on: it draws the transition itself. */
    private var duoActive = false
    private var duoCheckedAt = 0L

    private fun refreshDuo() {
        duoCheckedAt = SystemClock.uptimeMillis()
        val enabled = Settings.Secure.getString(contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES).orEmpty()
        duoActive = enabled.contains("org.duofold.live/")
        IslandBus.duoActive.value = duoActive
    }

    /** Glass style chosen and possible (Android 13+, portrait, no Duo Fold Live). */
    private fun glassStyle(): Boolean {
        val cfg = IslandSettings.config.value
        return cfg.foldAnimation && cfg.foldStyle == FOLD_STYLE_GLASS && glass != null && !duoActive &&
            (panel()?.rotation ?: Surface.ROTATION_0) == Surface.ROTATION_0
    }

    private fun setGlassPhase(p: GlassPhase) {
        glassPhase = p
        glassPhaseAt = SystemClock.uptimeMillis()
        main.removeCallbacks(glassWatch)
        if (p != GlassPhase.IDLE) main.postDelayed(glassWatch, 150)
    }

    private fun glassEnd(fadeMs: Long) {
        setGlassPhase(GlassPhase.IDLE)
        if (fadeMs > 0) glass?.fadeOut(fadeMs) else glass?.stop()
    }

    /** Hinge angle while the glass is involved; true = handled (the veil logic is skipped). */
    private fun glassAngle(prev: Float, a: Float): Boolean {
        val g = glass ?: return false
        when (glassPhase) {
            GlassPhase.IDLE -> {
                if (prev.isNaN() || !glassStyle() || !getSystemService(PowerManager::class.java).isInteractive) return false
                if (large == false && prev <= OPEN_START && a > OPEN_START) {
                    // Cover screen, hinge starts opening: photograph the cover content, then fold it away.
                    setGlassPhase(GlassPhase.CAPTURE_COVER)
                    capture { shot ->
                        if (glassPhase != GlassPhase.CAPTURE_COVER) return@capture
                        if (shot == null || large != false || liveAngle <= 2f) {
                            setGlassPhase(GlassPhase.IDLE)
                            return@capture
                        }
                        coverShot = shot
                        coverShotAt = SystemClock.uptimeMillis()
                        g.show(GlassOverlay.Mode.COVER, shot, liveAngle)
                        setGlassPhase(GlassPhase.COVER)
                    }
                    return true
                }
                if (large == true && prev >= CLOSE_START && a < CLOSE_START && a > switchAngle + 5) {
                    // Inner screen, hinge starts closing: the left half folds in over the live right half.
                    setGlassPhase(GlassPhase.CAPTURE_INNER)
                    capture { shot ->
                        if (glassPhase != GlassPhase.CAPTURE_INNER) return@capture
                        if (shot == null || large != true || liveAngle >= OPEN_ANGLE - 2) {
                            setGlassPhase(GlassPhase.IDLE)
                            return@capture
                        }
                        g.show(GlassOverlay.Mode.INNER_CLOSE, shot, liveAngle)
                        setGlassPhase(GlassPhase.INNER_CLOSE)
                    }
                    return true
                }
                return false
            }
            GlassPhase.CAPTURE_COVER, GlassPhase.CAPTURE_INNER -> return true
            GlassPhase.COVER -> {
                if (a <= 2f) glassEnd(150) else g.angle(a)
                return true
            }
            GlassPhase.INNER_OPEN -> return false // driven by the live opening (applyLive), together with the island
            GlassPhase.INNER_CLOSE -> {
                if (a >= OPEN_ANGLE - 2) glassEnd(250) else g.angle(a)
                return true
            }
        }
    }

    /** Panel switch; true = the glass takes over the transition. */
    private fun glassOnSwitch(toLarge: Boolean): Boolean {
        val g = glass ?: return false
        val now = SystemClock.uptimeMillis()
        if (toLarge) {
            val shot = coverShot
            val ok = (glassPhase == GlassPhase.COVER || glassPhase == GlassPhase.CAPTURE_COVER) && shot != null &&
                now - coverShotAt < 6000 && liveFresh() && liveAngle < OPEN_ANGLE - 6 && glassStyle()
            if (ok) {
                g.handoff(GlassOverlay.Mode.INNER_OPEN, shot, liveAngle)
                setGlassPhase(GlassPhase.INNER_OPEN)
                return true
            }
        } else if (glassPhase == GlassPhase.INNER_CLOSE || glassPhase == GlassPhase.CAPTURE_INNER) {
            setGlassPhase(GlassPhase.IDLE)
            g.blackOut()
            return true
        }
        if (glassPhase != GlassPhase.IDLE) glassEnd(0)
        return false
    }

    /** Hinge resting or stuck in a phase: let the glass go (e.g. Flex mode, or the screenshot never came). */
    private val glassWatch = object : Runnable {
        override fun run() {
            val now = SystemClock.uptimeMillis()
            val idle = now - liveChangedAt
            when (glassPhase) {
                GlassPhase.IDLE -> return
                GlassPhase.CAPTURE_COVER, GlassPhase.CAPTURE_INNER -> if (now - glassPhaseAt > 1500) glassEnd(0)
                GlassPhase.COVER -> if (idle > 1500 || now - liveAt > 1000) glassEnd(300)
                GlassPhase.INNER_CLOSE -> if (idle > 1000 || now - liveAt > 1000) glassEnd(300)
                GlassPhase.INNER_OPEN -> {} // ends with the live opening
            }
            if (glassPhase != GlassPhase.IDLE) main.postDelayed(this, 150)
        }
    }

    /** Screenshot of the current screen (accessibility API, Android 11+), at half resolution; null on failure. */
    private fun capture(done: (Bitmap?) -> Unit) {
        if (Build.VERSION.SDK_INT < 30) return done(null)
        try {
            takeScreenshot(Display.DEFAULT_DISPLAY, shotExecutor, object : TakeScreenshotCallback {
                override fun onSuccess(result: ScreenshotResult) {
                    val bmp = try {
                        val hw = Bitmap.wrapHardwareBuffer(result.hardwareBuffer, result.colorSpace)
                        val sw = hw?.copy(Bitmap.Config.ARGB_8888, false)
                        hw?.recycle()
                        sw?.let {
                            val scaled = Bitmap.createScaledBitmap(it, maxOf(1, it.width / 2), maxOf(1, it.height / 2), true)
                            if (scaled !== it) it.recycle()
                            scaled
                        }
                    } catch (_: Exception) {
                        null
                    } finally {
                        result.hardwareBuffer.close()
                    }
                    main.post { done(bmp) }
                }

                override fun onFailure(errorCode: Int) {
                    main.post { done(null) }
                }
            })
        } catch (_: Exception) {
            done(null)
        }
    }

    /** Glass transition with a simulated hinge (button "Aufklappen" / "Zuklappen"), on the current screen. */
    private fun glassDemo(opened: Boolean, slow: Float, fromX: Float) {
        val g = glass ?: return
        if (glassPhase != GlassPhase.IDLE) return
        setGlassPhase(GlassPhase.CAPTURE_COVER)
        capture { shot ->
            setGlassPhase(GlassPhase.IDLE)
            if (shot == null) {
                if (opened) veil?.play((950 * slow).toLong())
                startTravel(fromX, anchorY.toFloat(), (900 * slow).toLong())
                return@capture
            }
            fun sweep(from: Float, to: Float, ms: Long, end: () -> Unit) {
                ValueAnimator.ofFloat(from, to).apply {
                    duration = ms
                    addUpdateListener { g.angle(it.animatedValue as Float) }
                    doOnEnd { end() }
                    start()
                }
            }
            if (opened) {
                g.show(GlassOverlay.Mode.COVER, shot, 0f)
                sweep(0f, 95f, (700 * slow).toLong()) {
                    g.handoff(GlassOverlay.Mode.INNER_OPEN, shot, 95f)
                    startTravel(fromX, anchorY.toFloat(), (900 * slow).toLong(), 150)
                    sweep(95f, OPEN_ANGLE, (1000 * slow).toLong()) { g.stop() }
                }
            } else {
                g.show(GlassOverlay.Mode.INNER_CLOSE, shot, OPEN_ANGLE)
                sweep(OPEN_ANGLE, 95f, (900 * slow).toLong()) {
                    g.blackOut()
                    startTravel(fromX, anchorY.toFloat(), (900 * slow).toLong(), 150)
                }
            }
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        updatePosition()
    }

    private fun openIntent(alert: NotificationAlert) {
        val pi = alert.intent ?: return
        try {
            if (Build.VERSION.SDK_INT >= 34) {
                val opts = ActivityOptions.makeBasic()
                    .setPendingIntentBackgroundActivityStartMode(ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED)
                pi.send(this, 0, null, null, null, null, opts.toBundle())
            } else {
                pi.send()
            }
        } catch (_: Exception) {
        }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}
    override fun onInterrupt() {}

    override fun onDestroy() {
        IslandBus.serviceRunning = false
        hinge?.stop()
        hinge = null
        main.removeCallbacks(hingePoll)
        main.removeCallbacks(liveWatch)
        liveAnim?.cancel()
        removeAnchor()
        main.removeCallbacks(glassWatch)
        glass?.stop()
        shotExecutor.shutdown()
        travel?.cancel()
        veil?.stop()
        try {
            getSystemService(DisplayManager::class.java).unregisterDisplayListener(displayListener)
            getSystemService(SensorManager::class.java)?.unregisterListener(hingeListener)
        } catch (_: Exception) {
        }
        try {
            unregisterReceiver(receiver)
        } catch (_: Exception) {
        }
        view?.let {
            try {
                wm.removeView(it)
            } catch (_: Exception) {
            }
        }
        view = null
        owner?.destroy()
        scope.cancel()
        super.onDestroy()
    }
}

/** Fully open, for the live hinge. */
private const val OPEN_ANGLE = 168f

/** Closing below this angle starts the live closing veil / glass. */
private const val CLOSE_START = 160f

/** Opening above this angle (from closed) starts the glass on the cover screen. */
private const val OPEN_START = 4f

/** Minimal lifecycle + saved state owner so Compose can run inside a window that is not an activity. */
private class OverlayOwner : SavedStateRegistryOwner {
    private val registry = LifecycleRegistry(this)
    private val savedState = SavedStateRegistryController.create(this)
    override val lifecycle: Lifecycle get() = registry
    override val savedStateRegistry: SavedStateRegistry get() = savedState.savedStateRegistry

    fun start() {
        savedState.performRestore(null)
        registry.handleLifecycleEvent(Lifecycle.Event.ON_CREATE)
        registry.handleLifecycleEvent(Lifecycle.Event.ON_START)
        registry.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)
    }

    fun destroy() {
        registry.handleLifecycleEvent(Lifecycle.Event.ON_DESTROY)
    }
}

package com.bollshii.droidisland

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import android.os.BatteryManager
import android.os.SystemClock
import androidx.core.graphics.drawable.toBitmap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Demo animations for the settings screen (and for CI screenshots via adb broadcast). */
object Demo {
    const val ACTION = "com.bollshii.droidisland.DEMO"

    private var demoMediaJob: Job? = null

    fun trigger(ctx: Context, type: String) {
        when (type) {
            "notification" -> IslandBus.alerts.tryEmit(
                NotificationAlert(
                    appName = "DroidIsland",
                    title = "Neue Nachricht",
                    text = "So erscheint eine Benachrichtigung in der Island.",
                    icon = try {
                        ctx.packageManager.getApplicationIcon(ctx.packageName).toBitmap(128, 128)
                    } catch (_: Exception) {
                        null
                    },
                    intent = null,
                    durationMs = IslandSettings.config.value.alertSeconds * 1000L,
                )
            )
            "charging" -> IslandBus.alerts.tryEmit(
                ChargingAlert(ctx.getSystemService(BatteryManager::class.java).getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY), true)
            )
            "ringer" -> IslandBus.alerts.tryEmit(RingerAlert(silent = true, vibrate = false))
            "unfold", "fold" -> IslandBus.foldDemo.tryEmit((type == "unfold") to 1f)
            // Slow motion, so the CI emulator (slow screenshots) can capture the transition.
            "unfold-slow" -> IslandBus.foldDemo.tryEmit(true to 6f)
            "fold-slow" -> IslandBus.foldDemo.tryEmit(false to 6f)
            "media" -> startDemoMedia()
            "expand" -> {
                if (IslandBus.media.value == null) startDemoMedia()
                IslandBus.expandMediaRequests.tryEmit(Unit)
            }
        }
    }

    /** Shows a fake song for 20 seconds (only if no real media is playing). */
    private fun startDemoMedia() {
        if (IslandBus.media.value != null && demoMediaJob == null) return
        demoMediaJob?.cancel()
        IslandBus.media.value = MediaInfo(
            title = "Demo-Song",
            artist = "DroidIsland",
            art = demoArt(),
            playing = true,
            packageName = "demo",
            durationMs = 200_000,
            positionMs = 42_000,
            positionUpdateTime = SystemClock.elapsedRealtime(),
            speed = 1f,
        )
        demoMediaJob = CoroutineScope(Dispatchers.Main).launch {
            delay(20_000)
            if (IslandBus.media.value?.packageName == "demo") IslandBus.media.value = null
            demoMediaJob = null
        }
    }

    private fun demoArt(): Bitmap {
        val bmp = Bitmap.createBitmap(128, 128, Bitmap.Config.ARGB_8888)
        val paint = Paint().apply {
            shader = LinearGradient(0f, 0f, 128f, 128f, 0xFFFF2D55.toInt(), 0xFF5856D6.toInt(), Shader.TileMode.CLAMP)
        }
        Canvas(bmp).drawRect(0f, 0f, 128f, 128f, paint)
        return bmp
    }
}

package com.bollshii.droidagent.system

import android.app.AlarmManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.admin.DeviceAdminReceiver
import android.app.admin.DevicePolicyManager
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.core.app.NotificationCompat
import com.bollshii.droidagent.AppSettings
import com.bollshii.droidagent.R
import com.bollshii.droidagent.agent.Shell
import com.bollshii.droidagent.voice.StartHotwordActivity
import java.util.Calendar
import kotlin.concurrent.thread

/**
 * Restarts the phone automatically every N days at a set hour (e.g. every 3 days at 4 a.m.).
 * Rebooting needs root or DroidAgent as device owner – normal apps are not allowed to restart the phone.
 */
object AutoReboot {
    private const val CHANNEL = "auto_reboot"
    private const val POSTPONE_MS = 30 * 60_000L
    private const val MAX_POSTPONES = 8

    enum class Method(val label: String) { ROOT("Root"), DEVICE_OWNER("Geräteinhaber (Device Owner)") }

    fun admin(ctx: Context) = ComponentName(ctx, AdminReceiver::class.java)

    fun isDeviceOwner(ctx: Context) =
        ctx.getSystemService(DevicePolicyManager::class.java).isDeviceOwnerApp(ctx.packageName)

    /** How the phone can be restarted, or null if it can't. Runs `su` – call off the main thread. */
    fun method(ctx: Context): Method? = when {
        isDeviceOwner(ctx) -> Method.DEVICE_OWNER
        Shell.isRootAvailable() -> Method.ROOT
        else -> null
    }

    /** First restart time: [days] days from now at [hour] o'clock. */
    fun nextTime(now: Long, days: Int, hour: Int): Long = Calendar.getInstance().run {
        timeInMillis = now
        add(Calendar.DAY_OF_YEAR, days)
        set(Calendar.HOUR_OF_DAY, hour)
        set(Calendar.MINUTE, 0)
        set(Calendar.SECOND, 0)
        set(Calendar.MILLISECOND, 0)
        timeInMillis
    }

    /** (Re)plans the next restart counted from now – called when enabled and after every boot. */
    fun schedule(ctx: Context) {
        val s = AppSettings(ctx)
        if (!s.autoRebootEnabled) {
            cancel(ctx); return
        }
        s.rebootPostponed = 0
        setAlarm(ctx, nextTime(System.currentTimeMillis(), s.autoRebootDays, s.autoRebootHour))
    }

    fun cancel(ctx: Context) {
        ctx.getSystemService(AlarmManager::class.java).cancel(pending(ctx))
        AppSettings(ctx).nextReboot = 0L
    }

    private fun setAlarm(ctx: Context, at: Long) {
        val am = ctx.getSystemService(AlarmManager::class.java)
        val pi = pending(ctx)
        if (Build.VERSION.SDK_INT < 31 || am.canScheduleExactAlarms()) {
            am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
        } else {
            am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
        }
        AppSettings(ctx).nextReboot = at
    }

    private fun pending(ctx: Context) = PendingIntent.getBroadcast(
        ctx, 0, Intent(ctx, RebootReceiver::class.java), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    /** Restarts now. Returns an error message, or never returns on success. Call off the main thread. */
    fun rebootNow(ctx: Context): String {
        if (isDeviceOwner(ctx)) {
            return try {
                ctx.getSystemService(DevicePolicyManager::class.java).reboot(admin(ctx))
                "Neustart wurde abgelehnt."
            } catch (e: Exception) {
                "Neustart als Geräteinhaber fehlgeschlagen: ${e.message}"
            }
        }
        if (!Shell.isRootAvailable()) return "Kein Root und DroidAgent ist kein Geräteinhaber – Neustart nicht möglich."
        val r = Shell.run("svc power reboot || reboot", asRoot = true, timeoutSec = 30)
        return "Neustart per Root fehlgeschlagen: ${(r.stderr + r.stdout).trim().ifEmpty { "Code ${r.exitCode}" }}"
    }

    /** Alarm fired: restart, unless the phone is being used right now (then try again in 30 minutes). */
    internal fun onAlarm(ctx: Context) {
        val s = AppSettings(ctx)
        if (!s.autoRebootEnabled) return
        val inUse = ctx.getSystemService(PowerManager::class.java).isInteractive
        if (inUse && s.rebootPostponed < MAX_POSTPONES) {
            s.rebootPostponed = s.rebootPostponed + 1
            setAlarm(ctx, System.currentTimeMillis() + POSTPONE_MS)
            return
        }
        val error = rebootNow(ctx)
        // Still running → the restart failed. Tell the user and try again next cycle.
        notify(ctx, error)
        schedule(ctx)
    }

    private fun notify(ctx: Context, text: String) {
        val nm = ctx.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Automatischer Neustart", NotificationManager.IMPORTANCE_DEFAULT))
        nm.notify(
            11,
            NotificationCompat.Builder(ctx, CHANNEL)
                .setSmallIcon(R.drawable.ic_launcher_monochrome)
                .setContentTitle("Automatischer Neustart fehlgeschlagen")
                .setContentText(text)
                .setStyle(NotificationCompat.BigTextStyle().bigText(text))
                .build(),
        )
    }
}

/** Fires at the planned restart time. */
class RebootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val result = goAsync()
        thread {
            try {
                AutoReboot.onAlarm(context.applicationContext)
            } finally {
                result.finish()
            }
        }
    }
}

/** After a (re)boot or app update: plan the next restart and start the wake word listener again. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED && intent.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        val ctx = context.applicationContext
        val s = AppSettings(ctx)
        if (s.autoRebootEnabled) AutoReboot.schedule(ctx)
        if (s.hotwordEnabled && Settings.canDrawOverlays(ctx)) {
            try {
                ctx.startActivity(Intent(ctx, StartHotwordActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION))
            } catch (_: Exception) {
            }
        }
    }
}

/** Lets DroidAgent become device owner (`adb shell dpm set-device-owner …`), which allows restarting without root. */
class AdminReceiver : DeviceAdminReceiver()

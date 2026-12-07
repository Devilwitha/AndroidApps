package com.bollshii.droidagent.agent

import android.Manifest
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicInteger

/**
 * Runs commands inside Termux through its RUN_COMMAND service and waits for the result.
 * With android-tools in Termux and a local ADB connection (adb connect 127.0.0.1:…), commands can also run
 * with ADB-shell rights (input, screencap, pm grant, settings, cmd …) – without a PC and without root.
 *
 * Needs: Termux (GitHub/F-Droid build), "allow-external-apps=true" in ~/.termux/termux.properties and the
 * permission com.termux.permission.RUN_COMMAND for DroidAgent. DroidSetup (Windows) sets all of this up.
 */
object Termux {
    const val PKG = "com.termux"
    const val PERMISSION = "com.termux.permission.RUN_COMMAND"
    private const val PREFIX = "/data/data/com.termux/files/usr"
    const val HOME = "/data/data/com.termux/files/home"

    /** One-time setup inside Termux (also shown in the settings to copy). */
    const val SETUP_COMMAND =
        "mkdir -p ~/.termux && (grep -q '^allow-external-apps' ~/.termux/termux.properties 2>/dev/null || " +
            "echo 'allow-external-apps=true' >> ~/.termux/termux.properties) && termux-reload-settings; " +
            "pkg install -y android-tools"

    data class Result(val exitCode: Int?, val stdout: String, val stderr: String, val error: String?, val timedOut: Boolean)

    private val counter = AtomicInteger(0)

    fun isInstalled(ctx: Context): Boolean = try {
        ctx.packageManager.getPackageInfo(PKG, 0)
        true
    } catch (_: Exception) {
        false
    }

    fun hasPermission(ctx: Context): Boolean =
        ctx.checkSelfPermission(PERMISSION) == PackageManager.PERMISSION_GRANTED

    private fun requireReady(ctx: Context) {
        if (!isInstalled(ctx)) throw ToolError(
            "Termux ist nicht installiert. Am PC mit DroidSetup einrichten oder Termux von GitHub/F-Droid installieren (nicht die alte Play-Store-Version)."
        )
        if (!hasPermission(ctx)) throw ToolError(
            "DroidAgent darf Termux noch nicht steuern. In DroidAgent: Einstellungen → Termux & ADB → „Termux-Zugriff erlauben“ " +
                "(oder am PC: adb shell pm grant ${ctx.packageName} $PERMISSION – DroidSetup erledigt das)."
        )
    }

    /** Runs [args] with bash in Termux in the background and returns its output. */
    suspend fun run(ctx: Context, args: Array<String>, timeoutSec: Long, workDir: String? = null): Result {
        requireReady(ctx)
        val app = ctx.applicationContext
        val id = counter.incrementAndGet()
        val action = "${app.packageName}.TERMUX_RESULT_$id"
        val result = CompletableDeferred<Bundle?>()
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                result.complete(intent.getBundleExtra("result") ?: Bundle())
            }
        }
        // The result PendingIntent is sent by Termux with DroidAgent's identity, so the receiver need not be exported.
        ContextCompat.registerReceiver(app, receiver, IntentFilter(action), ContextCompat.RECEIVER_NOT_EXPORTED)
        try {
            val mutable = if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0
            val pending = PendingIntent.getBroadcast(
                app, 7000 + (id % 1000), Intent(action).setPackage(app.packageName),
                PendingIntent.FLAG_ONE_SHOT or PendingIntent.FLAG_UPDATE_CURRENT or mutable,
            )
            val intent = Intent("com.termux.RUN_COMMAND")
                .setClassName(PKG, "com.termux.app.RunCommandService")
                .putExtra("com.termux.RUN_COMMAND_PATH", "$PREFIX/bin/bash")
                .putExtra("com.termux.RUN_COMMAND_ARGUMENTS", args)
                .putExtra("com.termux.RUN_COMMAND_WORKDIR", workDir ?: HOME)
                .putExtra("com.termux.RUN_COMMAND_BACKGROUND", true)
                .putExtra("com.termux.RUN_COMMAND_PENDING_INTENT", pending)
            try {
                if (Build.VERSION.SDK_INT >= 26) app.startForegroundService(intent) else app.startService(intent)
            } catch (e: Exception) {
                throw ToolError("Termux konnte nicht gestartet werden: ${e.message}. Termux einmal öffnen und erneut versuchen.")
            }
            val bundle = withTimeoutOrNull(timeoutSec * 1000) { result.await() }
                ?: return Result(null, "", "", null, timedOut = true)
            val err = bundle.getInt("err", -1)
            val errmsg = bundle.getString("errmsg")
            return Result(
                exitCode = if (bundle.containsKey("exitCode")) bundle.getInt("exitCode") else null,
                stdout = bundle.getString("stdout").orEmpty(),
                stderr = bundle.getString("stderr").orEmpty(),
                // -1 (Activity.RESULT_OK) means Termux ran the command.
                error = if (err != -1) (errmsg ?: "Fehler $err") else null,
                timedOut = false,
            )
        } finally {
            try {
                app.unregisterReceiver(receiver)
            } catch (_: Exception) {
            }
        }
    }

    /**
     * Runs [args] with bash in a new, visible Termux session and brings Termux to the front
     * (for installations and sign-ins the user follows or types into).
     */
    fun openSession(ctx: Context, args: Array<String>, label: String) {
        requireReady(ctx)
        val intent = Intent("com.termux.RUN_COMMAND")
            .setClassName(PKG, "com.termux.app.RunCommandService")
            .putExtra("com.termux.RUN_COMMAND_PATH", "$PREFIX/bin/bash")
            .putExtra("com.termux.RUN_COMMAND_ARGUMENTS", args)
            .putExtra("com.termux.RUN_COMMAND_WORKDIR", HOME)
            .putExtra("com.termux.RUN_COMMAND_BACKGROUND", false)
            .putExtra("com.termux.RUN_COMMAND_SESSION_ACTION", "0")
            .putExtra("com.termux.RUN_COMMAND_COMMAND_LABEL", label)
        try {
            if (Build.VERSION.SDK_INT >= 26) ctx.startForegroundService(intent) else ctx.startService(intent)
        } catch (e: Exception) {
            throw ToolError("Termux konnte nicht gestartet werden: ${e.message}. Termux einmal öffnen und erneut versuchen.")
        }
        // Termux may not start its window from the background; DroidAgent is in the foreground and can.
        ctx.packageManager.getLaunchIntentForPackage(PKG)?.let {
            try {
                ctx.startActivity(it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            } catch (_: Exception) {
            }
        }
    }

    suspend fun shell(ctx: Context, command: String, timeoutSec: Long, workDir: String? = null): Result =
        run(ctx, arrayOf("-c", command), timeoutSec, workDir)

    /**
     * Finds a working ADB connection to this phone from Termux: an existing one, 127.0.0.1:5555 (after
     * "adb tcpip 5555" from a PC) or the port of wireless debugging (via mDNS). Then runs the command as shell user.
     */
    private val ADB_SCRIPT = """
command -v adb >/dev/null 2>&1 || { echo "adb fehlt in Termux. In Termux ausführen: pkg install -y android-tools" >&2; exit 127; }
pick() { adb devices 2>/dev/null | awk 'NR>1 && ${'$'}2=="device" {print ${'$'}1}' | head -n1; }
s=${'$'}(pick)
if [ -z "${'$'}s" ]; then adb connect 127.0.0.1:5555 >/dev/null 2>&1; sleep 1; s=${'$'}(pick); fi
if [ -z "${'$'}s" ]; then
  p=${'$'}(adb mdns services 2>/dev/null | awk '/_adb-tls-connect/ {print ${'$'}NF}' | sed -n 's/.*:\([0-9][0-9]*\)${'$'}/\1/p' | head -n1)
  if [ -n "${'$'}p" ]; then adb connect 127.0.0.1:${'$'}p >/dev/null 2>&1; sleep 1; s=${'$'}(pick); fi
fi
if [ -z "${'$'}s" ]; then
  echo "Keine lokale ADB-Verbindung. Entweder am PC 'adb tcpip 5555' ausführen (DroidSetup: Termux + ADB einrichten) oder Drahtloses Debugging einschalten und in Termux einmal koppeln: adb pair 127.0.0.1:<Port> <Code>." >&2
  exit 125
fi
adb -s "${'$'}s" shell "${'$'}1"
"""

    suspend fun adbShell(ctx: Context, command: String, timeoutSec: Long): Result {
        val first = run(ctx, arrayOf("-c", ADB_SCRIPT, "adb_shell", command), timeoutSec)
        if (first.exitCode != 125 || !canWriteSecureSettings(ctx)) return first
        // No connection: switch on wireless debugging (works once Termux's adb has been paired) and retry.
        val enabled = try {
            Settings.Global.getInt(ctx.contentResolver, "adb_wifi_enabled", 0) == 1
        } catch (_: Exception) {
            true
        }
        if (enabled) return first
        try {
            Settings.Global.putInt(ctx.contentResolver, "adb_wifi_enabled", 1)
        } catch (_: Exception) {
            return first
        }
        delay(2500)
        val second = run(ctx, arrayOf("-c", ADB_SCRIPT, "adb_shell", command), timeoutSec)
        return second.copy(stderr = "(Drahtloses Debugging wurde eingeschaltet)\n" + second.stderr)
    }

    private fun canWriteSecureSettings(ctx: Context) =
        ctx.checkSelfPermission(Manifest.permission.WRITE_SECURE_SETTINGS) == PackageManager.PERMISSION_GRANTED

    fun format(r: Result, timeoutSec: Long): String = buildString {
        if (r.timedOut) {
            append("Keine Antwort von Termux nach ${timeoutSec}s. Läuft der Befehl länger, timeout_seconds erhöhen. ")
            append("Kommt nie eine Antwort: Termux öffnen und prüfen, ob 'allow-external-apps=true' in ~/.termux/termux.properties steht.\n")
            return@buildString
        }
        if (r.error != null) {
            append("Termux-Fehler: ${r.error}\n")
            if (r.error.contains("allow-external-apps", ignoreCase = true)) {
                append("Lösung: in Termux ausführen: $SETUP_COMMAND\n")
            }
        }
        append("Exit-Code: ${r.exitCode ?: "?"}\n")
        if (r.stdout.isNotEmpty()) append("--- stdout ---\n").append(r.stdout).append('\n')
        if (r.stderr.isNotEmpty()) append("--- stderr ---\n").append(r.stderr).append('\n')
        if (r.stdout.isEmpty() && r.stderr.isEmpty()) append("(keine Ausgabe)\n")
    }
}

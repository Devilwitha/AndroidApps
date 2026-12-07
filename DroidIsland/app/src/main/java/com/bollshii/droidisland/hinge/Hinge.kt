package com.bollshii.droidisland.hinge

import android.app.WallpaperManager
import android.content.ComponentName
import android.content.Context
import android.os.Handler
import android.os.SystemClock
import com.bollshii.droidisland.IslandSettings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/**
 * Live hinge angle on Samsung foldables. Android's hinge sensor is not available to normal apps there;
 * Samsung's interactive fold wallpaper knows the angle and writes it to the system log on request.
 * [HingeHelper] reads that log with ADB or root rights and passes the angle on to the island.
 */
object Hinge {
    const val PORT = 47291
    const val PROTOCOL = 1

    /** Wallpaper command that makes Samsung's fold wallpaper log its current angle. */
    const val ACTION = "com.bollshii.droidisland.HINGE"

    /** Broadcast (from DroidSetup over ADB) that switches the mode: extra "mode" = 0 (off) or 1 (ADB). */
    const val ACTION_SET_MODE = "com.bollshii.droidisland.SET_HINGE"

    const val MODE_OFF = 0
    const val MODE_ADB = 1
    const val MODE_ROOT = 2

    private const val MAIN = "com.bollshii.droidisland.hinge.HingeHelper"
    private val FOLD_WALLPAPER = ComponentName("com.samsung.android.wallpaper.live", "com.samsung.android.wallpaper.live.fold.FoldInteractive")
    private val ANGLE = Regex("mCurrentAngle(?:=|\\[)([0-9]+(?:\\.[0-9]+)?)")

    /** Angle from a log line of Samsung's fold wallpaper that answers our command, else null. */
    fun parse(line: String): Float? {
        if (!line.contains("FoldInteractive") || !line.contains("onCommand") || !line.contains(ACTION)) return null
        if (!line.contains("isVisible=true") && !line.contains("isVisible[true]")) return null
        val v = ANGLE.find(line)?.groupValues?.get(1)?.toFloatOrNull() ?: return null
        return v.takeIf { it in 0f..180f }
    }

    /** Whether Samsung's interactive fold wallpaper is the current home wallpaper. */
    fun foldWallpaperActive(ctx: Context): Boolean =
        runCatching { WallpaperManager.getInstance(ctx).wallpaperInfo?.component == FOLD_WALLPAPER }.getOrDefault(false)

    private fun run(apk: String, arg: String) = "CLASSPATH=$apk app_process /system/bin $MAIN $arg"

    /** Starts the helper in its own session, so it keeps running after the shell (adb / su) ends. */
    private fun start(apk: String) = "CLASSPATH=$apk setsid app_process /system/bin $MAIN serve </dev/null >/dev/null 2>&1 &"

    /** For the PC; looks the APK up on the phone, so it also works after updates. */
    fun adbCommands(): String {
        val apk = "\$(pm path com.bollshii.droidisland | head -n1 | cut -d: -f2)"
        return "adb shell \"${run(apk, "wallpaper")}\"\n" +
            "adb shell \"${start(apk)}\"\n" +
            "adb shell am broadcast -a $ACTION_SET_MODE -p com.bollshii.droidisland --ei mode 1"
    }

    suspend fun rootWallpaper(ctx: Context): String = withContext(Dispatchers.IO) {
        runRoot(run(ctx.applicationInfo.sourceDir, "wallpaper"), 90).second.ifBlank { "Keine Ausgabe" }
    }

    suspend fun rootRestart(ctx: Context): String = withContext(Dispatchers.IO) {
        sendQuit()
        SystemClock.sleep(400)
        val (code, out) = runRoot(start(ctx.applicationInfo.sourceDir), 30)
        if (code == 0) "Helfer gestartet" else "Root verweigert oder fehlgeschlagen: $out"
    }

    fun startWithRoot(ctx: Context): Pair<Int, String> = runRoot(start(ctx.applicationInfo.sourceDir), 30)

    private fun sendQuit() {
        try {
            Socket().use { s ->
                s.connect(InetSocketAddress("127.0.0.1", PORT), 500)
                s.getOutputStream().write("quit\n".toByteArray())
                s.getOutputStream().flush()
            }
        } catch (_: IOException) {
        }
    }

    /** Runs [cmd] with su; (exit code, output). Exit code -1 = no root or timeout. */
    private fun runRoot(cmd: String, timeoutSec: Long): Pair<Int, String> {
        val p = try {
            ProcessBuilder("su", "-c", cmd).redirectErrorStream(true).start()
        } catch (e: IOException) {
            return -1 to "Kein Root (su nicht gefunden)"
        }
        val out = StringBuilder()
        val reader = thread(isDaemon = true) {
            runCatching { p.inputStream.bufferedReader().forEachLine { out.appendLine(it) } }
        }
        val done = p.waitFor(timeoutSec, TimeUnit.SECONDS)
        if (!done) p.destroy()
        reader.join(1000)
        return (if (done) p.exitValue() else -1) to out.toString().trim()
    }
}

/**
 * Connection from the island service to the helper. Reconnects on its own; in root mode it also starts the
 * helper. Angles arrive on [main].
 */
class HingeLink(private val ctx: Context, private val main: Handler, private val onAngle: (Float) -> Unit) {
    @Volatile
    var connected = false
        private set

    @Volatile
    var helperUid = -1
        private set

    @Volatile
    var state = "Verbinde …"
        private set

    @Volatile
    private var running = false

    @Volatile
    private var socket: Socket? = null
    private var lastRootStart = 0L

    fun start() {
        if (running) return
        running = true
        thread(name = "hinge-link", isDaemon = true) { loop() }
    }

    fun stop() {
        running = false
        runCatching { socket?.close() }
    }

    private fun loop() {
        while (running) {
            val mode = IslandSettings.config.value.hingeMode
            try {
                Socket().use { s ->
                    socket = s
                    s.connect(InetSocketAddress("127.0.0.1", Hinge.PORT), 1000)
                    s.tcpNoDelay = true
                    val r = s.getInputStream().bufferedReader()
                    val hello = r.readLine() ?: throw IOException("closed")
                    val parts = hello.split(' ')
                    helperUid = parts.firstOrNull { it.startsWith("uid=") }?.removePrefix("uid=")?.toIntOrNull() ?: -1
                    val protocol = parts.getOrNull(1)?.toIntOrNull() ?: 0
                    if (protocol < Hinge.PROTOCOL && mode == Hinge.MODE_ROOT) {
                        // Older helper after an update: end it, it is restarted below.
                        s.getOutputStream().write("quit\n".toByteArray())
                        throw IOException("old helper")
                    }
                    connected = true
                    state = "verbunden (" + (if (helperUid == 0) "Root" else "ADB") + ")"
                    while (running) {
                        val line = r.readLine() ?: break
                        if (line.startsWith("a ")) line.split(' ').getOrNull(1)?.toFloatOrNull()?.let { a -> main.post { onAngle(a) } }
                    }
                }
            } catch (_: IOException) {
            }
            connected = false
            socket = null
            if (!running) break
            if (IslandSettings.config.value.hingeMode == Hinge.MODE_ROOT) {
                val now = SystemClock.elapsedRealtime()
                if (lastRootStart == 0L || now - lastRootStart > 30_000) {
                    lastRootStart = now
                    state = "starte Helfer mit Root …"
                    val (code, out) = Hinge.startWithRoot(ctx)
                    state = if (code == 0) "Helfer gestartet, verbinde …" else "Root verweigert: ${out.ifBlank { "keine Antwort" }}"
                }
            } else {
                state = "Helfer nicht erreichbar – am PC in DroidSetup „5. Live-Scharnier“ ausführen (nach jedem Neustart des Handys)"
            }
            SystemClock.sleep(2500)
        }
    }
}

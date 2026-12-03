package com.bollshii.droidisland.hinge

import android.app.WallpaperManager
import android.content.ComponentName
import android.content.Context
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import android.os.Looper
import android.os.Process
import android.os.SystemClock
import java.io.IOException
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Method
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread

/**
 * Runs outside the app, started with app_process as the shell user (ADB) or as root:
 *
 *     CLASSPATH=<DroidIsland.apk> app_process /system/bin com.bollshii.droidisland.hinge.HingeHelper serve|wallpaper|stop
 *
 * - serve: Samsung's interactive fold wallpaper writes the hinge angle to the system log whenever DroidIsland
 *   sends it a wallpaper command. The helper reads that log (needs shell or root) and streams the angle to
 *   DroidIsland over 127.0.0.1:[Hinge.PORT]. Only angles go out; the only accepted input is "quit".
 * - wallpaper: puts Samsung's interactive fold wallpaper on both home screens (inner and cover).
 * - stop: ends a running helper.
 *
 * Approach after Duo Fold Live (MIT License, Copyright (c) 2026 Duo Fold Live contributors,
 * https://github.com/joeconsorti/duo-fold-live).
 */
object HingeHelper {
    private const val LIVE_PKG = "com.samsung.android.wallpaper.live"
    private val LIVE = ComponentName(LIVE_PKG, "$LIVE_PKG.fold.FoldInteractive")

    /** Samsung's wallpaper slots: 5 = home of the inner screen, 17 = home of the cover screen. */
    private val SLOTS = intArrayOf(5, 17)

    @JvmStatic
    fun main(args: Array<String>) {
        when (args.firstOrNull()) {
            "serve" -> serve()
            "stop" -> {
                println(if (stopRunning()) "Helfer beendet" else "Kein Helfer aktiv")
                System.exit(0)
            }
            "wallpaper" -> {
                val result = runCatching { applyWallpaper() }
                println(result.getOrElse { "FEHLER: " + describe(it) })
                System.exit(if (result.isSuccess) 0 else 1)
            }
            else -> {
                println("Aufruf: serve | wallpaper | stop")
                System.exit(2)
            }
        }
    }

    // ---------------------------------------------------------------- serve

    private fun serve() {
        val server = try {
            ServerSocket(Hinge.PORT, 8, InetAddress.getByName("127.0.0.1"))
        } catch (_: IOException) {
            println("Helfer läuft bereits")
            System.exit(0)
            return
        }
        println("Helfer läuft (uid ${Process.myUid()})")
        val clients = CopyOnWriteArrayList<Socket>()
        thread(name = "hinge-log", isDaemon = true) { readLog(clients) }
        while (true) {
            val s = try {
                server.accept()
            } catch (_: IOException) {
                continue
            }
            try {
                s.tcpNoDelay = true
                s.getOutputStream().write("hello ${Hinge.PROTOCOL} uid=${Process.myUid()}\n".toByteArray())
            } catch (_: IOException) {
                runCatching { s.close() }
                continue
            }
            clients.add(s)
            thread(name = "hinge-client", isDaemon = true) {
                try {
                    s.getInputStream().bufferedReader().forEachLine { if (it.trim() == "quit") System.exit(0) }
                } catch (_: IOException) {
                }
                clients.remove(s)
                runCatching { s.close() }
            }
        }
    }

    private fun readLog(clients: MutableList<Socket>) {
        while (true) {
            try {
                val p = ProcessBuilder("logcat", "-v", "epoch", "-T", "1", "-s", "SprWallpaper|FoldInteractive:V", "*:S")
                    .redirectErrorStream(true).start()
                p.inputStream.bufferedReader().forEachLine { line ->
                    val angle = Hinge.parse(line) ?: return@forEachLine
                    // Never pass on buffered old lines as the current angle.
                    val stamp = line.trim().substringBefore(' ').toDoubleOrNull() ?: return@forEachLine
                    val age = System.currentTimeMillis() - (stamp * 1000).toLong()
                    if (age < -100 || age > 1500) return@forEachLine
                    val msg = "a $angle $age\n".toByteArray()
                    for (c in clients) {
                        try {
                            c.getOutputStream().write(msg)
                        } catch (_: IOException) {
                            clients.remove(c)
                            runCatching { c.close() }
                        }
                    }
                }
                p.destroy()
            } catch (_: Exception) {
            }
            SystemClock.sleep(1000)
        }
    }

    private fun stopRunning(): Boolean = try {
        Socket().use { s ->
            s.connect(InetSocketAddress("127.0.0.1", Hinge.PORT), 1000)
            s.getOutputStream().write("quit\n".toByteArray())
            s.getOutputStream().flush()
            SystemClock.sleep(300)
        }
        true
    } catch (_: IOException) {
        false
    }

    // ---------------------------------------------------------------- wallpaper

    private fun applyWallpaper(): String {
        val uid = Process.myUid()
        check(uid == 0 || uid == 2000) { "Braucht ADB (shell) oder Root, läuft als uid $uid" }
        val model = Build.MODEL.orEmpty()
        val video = when {
            Regex("SM-F966[A-Z0-9]+(/DS)?").matches(model) -> "video_002.mp4" // Z Fold 7
            Regex("SM-F97[16][A-Z0-9]+(/DS)?").matches(model) -> "video_001.mp4" // Z Fold 8
            else -> error("Unbekanntes Modell $model – der Fold-Hintergrund ist nur für Galaxy Z Fold 7/8 bekannt")
        }
        @Suppress("DEPRECATION")
        if (Looper.getMainLooper() == null) Looper.prepareMainLooper()
        bootstrapFramework()
        val ctx = systemContext().createPackageContext("com.android.shell", 0)
        try {
            ctx.packageManager.getServiceInfo(LIVE, 0)
        } catch (e: Exception) {
            error("Samsungs interaktiver Fold-Hintergrund ($LIVE_PKG) fehlt auf diesem Handy")
        }
        val wm = WallpaperManager.getInstance(ctx)
        val int = Int::class.javaPrimitiveType
        val getInfo = WallpaperManager::class.java.getMethod("getWallpaperInfo", int, int)
        val getExtras = WallpaperManager::class.java.getMethod("getWallpaperExtras", int, int)
        val binder = Class.forName("android.os.ServiceManager").getMethod("getService", String::class.java).invoke(null, "wallpaper") as IBinder
        val api = Class.forName("android.app.IWallpaperManager")
        val remote = Class.forName("android.app.IWallpaperManager\$Stub").getMethod("asInterface", IBinder::class.java).invoke(null, binder)
        val builderClass = Class.forName("android.app.wallpaper.WallpaperDescription\$Builder")
        val builder = builderClass.getConstructor().newInstance()
        builderClass.getMethod("setComponent", ComponentName::class.java).invoke(builder, LIVE)
        val description = builderClass.getMethod("build").invoke(builder)
        val setters = api.methods.filter { it.name == "setWallpaperComponentChecked" && it.parameterCount == 5 }
        check(setters.size == 1) { "Wallpaper-Schnittstelle dieses Android nicht erkannt – nichts geändert" }
        val setter = setters[0]

        // Reuse Samsung's own settings when one slot already has the right wallpaper.
        var template: Bundle? = null
        for (slot in SLOTS) if (matches(wm, getInfo, getExtras, slot, video)) {
            template = Bundle(getExtras.invoke(wm, slot, 0) as Bundle)
            break
        }
        if (template == null) {
            template = Bundle().apply {
                putBundle("serviceSettings", Bundle().apply {
                    putString("filename", video)
                    putInt("thumbnail_frame_no", if (video == "video_002.mp4") 0 else 545)
                })
                putBoolean("isPreloaded", true)
                putBoolean("isFixedOrientation", false)
                putString("saContentCategory", "Featured")
                putString("saContentId", "Featured_Signature_Folding")
                putString("wallpaperId", SimpleDateFormat("yyyyMMddHHmmss", Locale.US).format(Date()))
            }
        }
        val out = StringBuilder()
        for (slot in SLOTS) {
            val label = if (slot == 5) "Innenbildschirm" else "Außendisplay"
            if (!matches(wm, getInfo, getExtras, slot, video)) {
                setter.invoke(remote, description, "com.android.shell", slot, 0, Bundle(template))
                var ok = false
                for (i in 0 until 20) {
                    SystemClock.sleep(150)
                    if (matches(wm, getInfo, getExtras, slot, video)) {
                        ok = true
                        break
                    }
                }
                check(ok) { "$label: Hintergrund wurde nicht übernommen" }
                out.append("✓ $label: Fold-Hintergrund gesetzt\n")
            } else {
                out.append("✓ $label: Fold-Hintergrund war schon aktiv\n")
            }
        }
        return out.append("Sperrbildschirm unverändert.").toString()
    }

    private fun matches(wm: WallpaperManager, info: Method, extras: Method, slot: Int, video: String): Boolean {
        val i = info.invoke(wm, slot, 0) as? android.app.WallpaperInfo ?: return false
        val b = extras.invoke(wm, slot, 0) as? Bundle ?: return false
        return i.component == LIVE && b.getBundle("serviceSettings")?.getString("filename") == video
    }

    /** A system context in a plain app_process (same trick as scrcpy), with Duo Fold Live's way as fallback. */
    private fun systemContext(): Context {
        val at = Class.forName("android.app.ActivityThread")
        return try {
            val thread = at.getDeclaredConstructor().apply { isAccessible = true }.newInstance()
            at.getDeclaredField("sCurrentActivityThread").apply { isAccessible = true }.set(null, thread)
            at.getDeclaredField("mSystemThread").apply { isAccessible = true }.setBoolean(thread, true)
            at.getDeclaredMethod("getSystemContext").invoke(thread) as Context
        } catch (e: Exception) {
            val thread = at.getMethod("currentActivityThread").invoke(null) ?: at.getMethod("systemMain").invoke(null)
            at.getMethod("getSystemContext").invoke(thread) as Context
        }
    }

    /** Android 16+: a standalone process has no shared framework memory; without it the binder caches misbehave. */
    private fun bootstrapFramework() {
        runCatching { Class.forName("android.app.PropertyInvalidatedCache").getMethod("disableForTestMode").invoke(null) }
        val memory = try {
            Class.forName("com.android.internal.os.ApplicationSharedMemory")
        } catch (_: ClassNotFoundException) {
            return
        }
        val existing = try {
            memory.getMethod("getInstance").invoke(null)
        } catch (_: Exception) {
            null
        }
        if (existing != null) return
        runCatching {
            val instance = memory.getMethod("create").invoke(null)
            memory.getMethod("setInstance", memory).invoke(null, instance)
        }
    }

    private fun describe(t: Throwable): String {
        var e = t
        while (e is InvocationTargetException && e.cause != null) e = e.cause!!
        return (e.message ?: e.javaClass.simpleName)
    }
}

package com.bollshii.droidlink

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlin.concurrent.thread

/**
 * "Nach dem Neustart": each time the app is opened, checks what a restart of the phone undoes and sets it again. Works
 * as the shell user through the app's own ADB connection ([SelfAdb.withShell]): finds wireless debugging on its new
 * port (no new pairing) and switches ADB over TCP (port 5555) on again, sets the orientation overrides for The
 * Division, starts Shizuku, reconnects Duo Fold Live and checks accessibility services, overlay and notification
 * permissions. Apps that are not installed are skipped.
 */
object Restore {
    private const val TAG = "DroidLink"

    enum class State { RUN, OK, FIXED, INFO, FAIL, SKIP }
    data class Step(val key: String, val title: String, val state: State, val note: String)

    // ---- state for the UI; the list is only changed on the main thread
    val steps = mutableStateListOf<Step>()
    var running by mutableStateOf(false)
    var summary by mutableStateOf("")
    var needPair by mutableStateOf(false)
    private var lastRun = 0L
    private var lastOk = false
    private var again = false

    const val SHIZUKU = "moe.shizuku.privileged.api"
    const val DUO = "org.duofold.live"
    const val DUO_A11Y = "org.duofold.live/org.duofold.live.StandaloneService"
    const val ISLAND_A11Y = "com.bollshii.droidisland/com.bollshii.droidisland.IslandAccessibilityService"
    /** Text of Duo Fold Live's notification (id 112) while it is connected and reads the hinge. */
    const val DUO_ACTIVE = "Live hinge control active"
    private const val DUO_NOTIFICATION = 112
    const val REVERSE_LANDSCAPE = "OVERRIDE_LANDSCAPE_ORIENTATION_TO_REVERSE_LANDSCAPE"
    const val ANY_ORIENTATION = "OVERRIDE_ANY_ORIENTATION"
    const val TO_USER = "OVERRIDE_ANY_ORIENTATION_TO_USER"

    /**
     * Shizuku's own starter (libshizuku.so in its app folder; start.sh for old versions), in the foreground as from
     * `adb shell`: it moves itself out of the ADB session's cgroup and starts the server, then ends.
     */
    private const val START_SHIZUKU =
        "p=\$(pm path $SHIZUKU | grep base.apk | head -n 1); d=\${p#package:}; d=\${d%/base.apk}; s=; " +
            "for f in \"\$d/lib/arm64/libshizuku.so\" \"\$d\"/lib/*/libshizuku.so; do [ -f \"\$f\" ] && { s=\$f; break; }; done; " +
            "if [ -n \"\$s\" ]; then echo \"start: \$s\"; \"\$s\"; else sh /sdcard/Android/data/$SHIZUKU/start.sh; fi < /dev/null 2>&1"

    private val main by lazy { Handler(Looper.getMainLooper()) }

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("restore", Context.MODE_PRIVATE)

    /** Package of the game; empty: found by name ("division"). Set by intent for the emulator test. */
    fun setGame(ctx: Context, pkg: String) = prefs(ctx).edit().putString("game", pkg.trim()).apply()
    private fun gameOverride(ctx: Context) = prefs(ctx).getString("game", "") ?: ""

    /**
     * On opening the app: runs once per start of the app process (so after every restart of the phone), again after a
     * few minutes, and again on every opening while the last run could not connect. Only once the app's key is known to
     * the phone (paired or confirmed) – before that it would only switch on wireless debugging for nothing.
     */
    fun autoRun(ctx: Context) {
        if (running) return
        if (lastOk && SystemClock.elapsedRealtime() - lastRun < 3 * 60_000) return
        if (!Remote.trusted(ctx)) {
            // Not paired yet: the card shows how to pair, "Jetzt prüfen" still tries.
            if (steps.isEmpty()) {
                needPair = true
                set(Step("adb", "ADB-Verbindung", State.FAIL, "DroidLink ist noch nicht mit dem Drahtlosen Debugging gekoppelt."))
            }
            return
        }
        run(ctx)
    }

    /** Checks and sets everything now; while a run is going on, once more after it. Main thread. */
    fun run(ctx: Context) {
        if (running) {
            again = true
            return
        }
        running = true
        summary = ""
        needPair = false
        lastRun = SystemClock.elapsedRealtime()
        steps.clear()
        val app = ctx.applicationContext
        Log.i(TAG, "Neustart-Check beginnt")
        thread(name = "restore") {
            var connected = false
            try {
                connected = Runner(app).all()
            } catch (e: SelfAdb.NeedsPairing) {
                needPair = true
                set(Step("adb", "ADB-Verbindung", State.FAIL, "DroidLink ist noch nicht mit dem Drahtlosen Debugging gekoppelt."))
            } catch (e: Exception) {
                Log.w(TAG, "restore", e)
                set(Step("adb", "ADB-Verbindung", State.FAIL, e.message ?: e.javaClass.simpleName))
            } finally {
                main.post {
                    val fixed = steps.count { it.state == State.FIXED }
                    val failed = steps.count { it.state == State.FAIL }
                    summary = when {
                        failed > 0 -> "$failed Punkt(e) gehen nicht" + if (fixed > 0) ", $fixed neu eingestellt" else ""
                        fixed > 0 -> "$fixed Punkt(e) neu eingestellt, der Rest war in Ordnung"
                        else -> "Alles in Ordnung"
                    }
                    lastOk = connected
                    lastRun = SystemClock.elapsedRealtime()
                    running = false
                    Log.i(TAG, "Neustart-Check fertig: $summary")
                    if (again) {
                        again = false
                        run(app)
                    }
                }
            }
        }
    }

    private fun set(step: Step) = main.post {
        Log.i(TAG, "Neustart-Check ${step.key}: ${step.state} ${step.note}")
        val i = steps.indexOfFirst { it.key == step.key }
        if (i >= 0) steps[i] = step else steps.add(step)
    }

    // ------------------------------------------------------------ the work, on the shell

    private class Runner(val ctx: Context) {
        lateinit var sh: SelfAdb.Shell
        var shizukuOk = false
        var shizukuStarted = false

        fun set(key: String, title: String, state: State, note: String = "") = Restore.set(Step(key, title, state, note))

        /** True if the own ADB connection worked. */
        fun all(): Boolean {
            set("adb", "ADB-Verbindung", State.RUN, "verbindet …")
            // Port 5555 first: switching it on restarts adbd, which must not happen after Shizuku was started from it.
            val tcpTitle = "ADB über TCP (adb connect 127.0.0.1:${Remote.ADB_PORT})"
            if (Remote.adbTcpOpen()) set("tcp", tcpTitle, State.OK, "an")
            else {
                set("tcp", tcpTitle, State.RUN, "sucht das Drahtlose Debugging (neuer Port nach dem Neustart) …")
                try {
                    SelfAdb.enableTcp(ctx)
                    set("tcp", tcpTitle, State.FIXED, "wieder eingeschaltet, über das Drahtlose Debugging ohne neu zu koppeln – bis zum nächsten Neustart, auch mobil")
                } catch (e: SelfAdb.NeedsPairing) {
                    throw e
                } catch (e: Exception) {
                    set("tcp", tcpTitle, State.FAIL, e.message ?: e.javaClass.simpleName)
                }
            }
            SelfAdb.withShell(ctx) { s ->
                sh = s
                val port = s.run("getprop service.adb.tls.port").trim().toIntOrNull() ?: 0
                set(
                    "adb", "ADB-Verbindung", State.OK,
                    (if (s.via == "tcp") "verbunden über Port ${Remote.ADB_PORT}" else "verbunden über Drahtloses Debugging, ohne neu zu koppeln") +
                        if (port > 0) " · Drahtloses Debugging läuft auf Port $port" else "",
                )
                guarded("game", "The Division") { game() }
                guarded("shizuku", "Shizuku") { shizuku() }
                guarded("duo", "Duo Fold Live") { duo() }
                guarded("island", "DroidIsland: Bedienungshilfe") { accessibility("island", "DroidIsland: Bedienungshilfe", ISLAND_A11Y, false) }
            }
            return true
        }

        fun guarded(key: String, title: String, block: () -> Unit) {
            try {
                block()
            } catch (e: Exception) {
                Log.w(TAG, "restore $key", e)
                set(key, title, State.FAIL, e.message ?: e.javaClass.simpleName)
            }
        }

        fun installed(pkg: String) = sh.run("pm path $pkg").contains("package:")

        // ---- The Division: orientation overrides (am compat)

        fun compatDump() = sh.run("dumpsys platform_compat | grep 'name=OVERRIDE_'", 20000)

        fun game() {
            val pkg = gameOverride(ctx).ifBlank { null } ?: findGame(sh.run("pm list packages"))
            if (pkg == null || !installed(pkg)) {
                set("game", "The Division", State.SKIP, "nicht installiert")
                return
            }
            val playing = sh.run("pidof $pkg").isNotBlank()
            set("game", "The Division", State.INFO, pkg + if (playing) " · läuft gerade" else "")
            var dump = compatDump()
            for ((flag, want) in listOf(REVERSE_LANDSCAPE to true, ANY_ORIENTATION to true, TO_USER to false)) {
                val key = "game:$flag"
                val title = "The Division: $flag " + if (want) "an" else "aus"
                val now = compatEnabled(dump, flag, pkg)
                if (now == null) {
                    set(key, title, if (want) State.FAIL else State.OK, "gibt es auf diesem Android nicht")
                    continue
                }
                if (now == want) {
                    set(key, title, State.OK, if (want) "ist noch gesetzt" else "ist aus, wie gewollt")
                    continue
                }
                // --no-kill: a running game is not ended; the change applies from its next start.
                val out = sh.run("am compat ${if (want) "enable" else "disable"} --no-kill $flag $pkg")
                dump = compatDump()
                if (compatEnabled(dump, flag, pkg) == want) {
                    set(key, title, State.FIXED, (if (want) "neu gesetzt" else "ausgeschaltet") + if (playing) " – gilt ab dem nächsten Start des Spiels" else "")
                } else {
                    set(key, title, State.FAIL, out.ifBlank { "am compat hat nichts geändert" })
                }
            }
        }

        // ---- Shizuku

        fun shizukuRunning() = sh.run("pidof shizuku_server").isNotBlank() || ShizukuInput.running

        fun shizuku() {
            if (!installed(SHIZUKU)) {
                set("shizuku", "Shizuku", State.SKIP, "nicht installiert")
                return
            }
            if (shizukuRunning()) {
                shizukuOk = true
                set("shizuku", "Shizuku", State.OK, "läuft")
                return
            }
            set("shizuku", "Shizuku", State.RUN, "wird gestartet …")
            var out = ""
            for (attempt in 1..2) {
                // A second try if the server does not stay up (its starter first ends an old server itself).
                out = sh.run(START_SHIZUKU, 40000)
                Log.i(TAG, "Shizuku-Start $attempt: $out")
                var seen = 0
                repeat(40) {
                    // Up only when it is still there a moment later.
                    seen = if (shizukuRunning()) seen + 1 else 0
                    if (seen >= 3) {
                        shizukuOk = true
                        shizukuStarted = true
                        main.post { runCatching { ShizukuInput.bind() } } // DroidLink's own input over Shizuku
                        val with = if (out.contains("libshizuku.so")) "libshizuku.so" else "start.sh"
                        set("shizuku", "Shizuku", State.FIXED, "gestartet (mit $with" + if (attempt > 1) ", im zweiten Versuch)" else ")")
                        return
                    }
                    Thread.sleep(700)
                }
            }
            set("shizuku", "Shizuku", State.FAIL, "startet nicht: " + out.lines().filter { it.isNotBlank() }.takeLast(3).joinToString(" · ").ifBlank { "keine Ausgabe" })
        }

        // ---- Duo Fold Live

        fun duoNotice(): String? =
            notificationText(sh.run("dumpsys notification --noredact | grep -e 'NotificationRecord(' -e 'android.text='", 20000), DUO, DUO_NOTIFICATION)

        fun waitDuo(ms: Long): String? {
            val end = SystemClock.elapsedRealtime() + ms
            var n = duoNotice()
            while (n?.contains(DUO_ACTIVE) != true && SystemClock.elapsedRealtime() < end) {
                Thread.sleep(1000)
                n = duoNotice()
            }
            return n
        }

        fun duo() {
            val title = "Duo Fold Live: Verbindung zu Shizuku"
            if (!installed(DUO)) {
                set("duo", "Duo Fold Live", State.SKIP, "nicht installiert")
                return
            }
            set("duo", title, State.RUN, "prüft …")
            // Permissions first, so that a restart of the app already has them.
            overlay()
            notifications()
            var restarted = false
            var notice = duoNotice()
            if (notice?.contains(DUO_ACTIVE) != true && shizukuStarted) notice = waitDuo(8000) // it may find Shizuku by itself
            when {
                notice?.contains(DUO_ACTIVE) == true -> set("duo", title, State.OK, DUO_ACTIVE)
                notice?.contains("authorization", true) == true -> set("duo", title, State.FAIL, "Shizuku-Berechtigung fehlt: in Shizuku Duo Fold Live erlauben ($notice)")
                !shizukuOk -> set("duo", title, State.FAIL, "wartet auf Shizuku" + if (notice != null) " ($notice)" else "")
                notice == null || needsRestart(notice) -> {
                    set("duo", title, State.RUN, "wird neu gestartet …")
                    sh.run("am force-stop $DUO")
                    Thread.sleep(800)
                    sh.run("am start -n $DUO/$DUO.MainActivity")
                    restarted = true
                    Thread.sleep(2500) // its screen starts the background service
                    sh.run("am start -n ${ctx.packageName}/${MainActivity::class.java.name}")
                    // A stopped app can lose its accessibility service: put it in again before waiting.
                    accessibility("duo:a11y", "Duo Fold Live: Bedienungshilfe", DUO_A11Y, true)
                    notice = waitDuo(25000)
                    if (notice?.contains(DUO_ACTIVE) == true) set("duo", title, State.FIXED, "neu gestartet – $DUO_ACTIVE")
                    else set("duo", title, State.FAIL, "auch nach dem Neustart nicht: " + (notice ?: "keine Meldung der App"))
                }
                else -> {
                    notice = waitDuo(6000)
                    set("duo", title, if (notice?.contains(DUO_ACTIVE) == true) State.OK else State.INFO, notice ?: "")
                }
            }
            if (!restarted) accessibility("duo:a11y", "Duo Fold Live: Bedienungshilfe", DUO_A11Y, false)
            val perm = "Duo Fold Live: Shizuku-Berechtigung"
            when {
                notice?.contains(DUO_ACTIVE) == true -> set("duo:perm", perm, State.OK, "erteilt")
                notice?.contains("authorization", true) == true -> set("duo:perm", perm, State.FAIL, "fehlt – in Shizuku unter Apps erlauben")
                else -> set("duo:perm", perm, State.INFO, "nicht prüfbar, solange die App nicht verbunden ist")
            }
        }

        fun overlay() {
            val title = "Duo Fold Live: Über anderen Apps anzeigen"
            if (sh.run("appops get $DUO SYSTEM_ALERT_WINDOW").contains("SYSTEM_ALERT_WINDOW: allow")) {
                set("duo:overlay", title, State.OK, "erlaubt")
                return
            }
            sh.run("appops set $DUO SYSTEM_ALERT_WINDOW allow")
            if (sh.run("appops get $DUO SYSTEM_ALERT_WINDOW").contains("SYSTEM_ALERT_WINDOW: allow")) set("duo:overlay", title, State.FIXED, "wieder erlaubt")
            else set("duo:overlay", title, State.FAIL, "ließ sich nicht erlauben")
        }

        fun notifications() {
            val title = "Duo Fold Live: Benachrichtigungen"
            fun granted() = sh.run("dumpsys package $DUO | grep 'POST_NOTIFICATIONS: granted='").contains("granted=true")
            if (granted()) {
                set("duo:notify", title, State.OK, "erlaubt")
                return
            }
            sh.run("pm grant $DUO android.permission.POST_NOTIFICATIONS")
            if (granted()) set("duo:notify", title, State.FIXED, "wieder erlaubt")
            else set("duo:notify", title, State.FAIL, "ließ sich nicht erlauben")
        }

        // ---- accessibility services

        /** Makes sure the accessibility service [component] is on; [refresh] switches it off and on again (new binding). */
        fun accessibility(key: String, title: String, component: String, refresh: Boolean) {
            if (!installed(component.substringBefore('/'))) {
                set(key, title, State.SKIP, "App nicht installiert")
                return
            }
            val list = services(sh.run("settings get secure enabled_accessibility_services"))
            val on = list.any { sameComponent(it, component) }
            val crashed = crashed(sh.run("dumpsys accessibility | grep -i 'crashed services'"), component)
            if (on && !crashed && !refresh) {
                set(key, title, State.OK, "an")
                return
            }
            val others = list.filter { !sameComponent(it, component) }
            if (on) {
                putServices(others)
                Thread.sleep(700)
            }
            putServices(others + component)
            sh.run("settings put secure accessibility_enabled 1")
            val now = services(sh.run("settings get secure enabled_accessibility_services")).any { sameComponent(it, component) }
            when {
                !now -> set(key, title, State.FAIL, "ließ sich nicht eintragen")
                on && !crashed -> set(key, title, State.OK, "an (zur Sicherheit neu eingetragen)")
                on -> set(key, title, State.FIXED, "war abgestürzt – neu eingetragen")
                else -> set(key, title, State.FIXED, "war rausgeflogen – wieder eingetragen")
            }
        }

        fun putServices(list: List<String>) {
            if (list.isEmpty()) sh.run("settings delete secure enabled_accessibility_services")
            else sh.run("settings put secure enabled_accessibility_services '${list.joinToString(":")}'")
        }
    }

    // ------------------------------------------------------------ parsing (also used by the unit tests)

    /** The game among `pm list packages`: a package with "division" in its name, Ubisoft's first. */
    fun findGame(packages: String): String? {
        val all = packages.lines().map { it.trim().removePrefix("package:").trim() }.filter { it.contains("division", true) }
        return all.firstOrNull { it.contains("ubisoft", true) } ?: all.firstOrNull()
    }

    /**
     * Whether the compat change [name] is on for [pkg], from `dumpsys platform_compat`
     * ("ChangeId(…; name=…; disabled; packageOverrides={pkg=true}; …)"). Null if the phone does not know the change.
     */
    fun compatEnabled(dump: String, name: String, pkg: String): Boolean? {
        val line = dump.lines().firstOrNull { it.contains("name=$name;") || it.contains("name=$name)") } ?: return null
        val overrides = Regex("packageOverrides=\\{([^}]*)\\}").find(line)?.groupValues?.get(1)
        overrides?.split(",")?.map { it.trim() }?.forEach { e ->
            if (e.substringBefore('=') == pkg) return e.substringAfter('=').trim().startsWith("true")
        }
        return !Regex(";\\s*disabled\\s*[;)]").containsMatchIn(line)
    }

    /** Text of the notification [id] of [pkg] from `dumpsys notification --noredact` (headers and android.text lines suffice). */
    fun notificationText(dump: String, pkg: String, id: Int): String? {
        val text = Regex("android\\.text=\\w+ \\((.*)\\)\\s*$")
        val idRe = Regex(" id=(-?\\d+) ")
        var inPkg = false
        var isId = false
        var other: String? = null
        for (line in dump.lineSequence()) {
            if (line.contains("NotificationRecord(")) {
                inPkg = line.contains("pkg=$pkg ")
                isId = idRe.find(line)?.groupValues?.get(1)?.toIntOrNull() == id
                continue
            }
            if (!inPkg) continue
            val m = text.find(line) ?: continue
            if (isId) return m.groupValues[1]
            if (other == null) other = m.groupValues[1]
        }
        return other
    }

    /** Duo Fold Live is waiting for Shizuku: a restart of the app connects it again. */
    fun needsRestart(notice: String) =
        notice.contains("Shizuku", true) || notice.contains("privileged access", true) || notice.contains("unavailable", true)

    /** Entries of the secure setting enabled_accessibility_services ("null" when empty). */
    fun services(setting: String): List<String> =
        setting.trim().split(':').map { it.trim() }.filter { it.isNotEmpty() && it != "null" && it.contains('/') }

    /** "pkg/.Cls" and "pkg/pkg.Cls" are the same component. */
    fun sameComponent(a: String, b: String): Boolean {
        fun full(c: String): String {
            val pkg = c.substringBefore('/')
            val cls = c.substringAfter('/')
            return "$pkg/" + if (cls.startsWith(".")) pkg + cls else cls
        }
        return full(a) == full(b)
    }

    /** Whether `dumpsys accessibility` lists [component] among its crashed services. */
    fun crashed(lines: String, component: String): Boolean {
        val pkg = component.substringBefore('/')
        val cls = component.substringAfter('/')
        return lines.lines().any { it.contains("rashed services", true) && it.contains("$pkg/") && (it.contains(cls) || it.contains(cls.removePrefix(pkg))) }
    }
}

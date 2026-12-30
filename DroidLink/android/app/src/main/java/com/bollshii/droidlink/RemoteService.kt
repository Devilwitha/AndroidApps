package com.bollshii.droidlink

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.Network
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import java.io.BufferedInputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.atomic.AtomicBoolean
import javax.net.ssl.SSLSocket
import kotlin.concurrent.thread

/**
 * Remote access: keeps the control connection to the server, opens a data connection for every ADB connection the
 * server asks for and joins it to adbd on 127.0.0.1:5555. Reconnects after network changes and errors, switches ADB
 * over TCP on again after a restart (in a Wi-Fi, once the app is paired) and asks the user before a new PC may connect.
 */
class RemoteService : Service() {
    companion object {
        private const val TAG = "DroidLink"
        private const val CHANNEL = "remote"
        private const val CHANNEL_ASK = "remote_ask"
        private const val NOTIFICATION_ID = 7
        private const val ACTION_STOP = "com.bollshii.droidlink.REMOTE_STOP"
        private const val ACTION_ANSWER = "com.bollshii.droidlink.REMOTE_ANSWER"
        private const val ACTION_RECONNECT = "com.bollshii.droidlink.REMOTE_RECONNECT"

        @Volatile
        var running = false
            private set

        fun start(ctx: Context) {
            ContextCompat.startForegroundService(ctx, Intent(ctx, RemoteService::class.java))
        }

        fun stop(ctx: Context) {
            ctx.stopService(Intent(ctx, RemoteService::class.java))
        }

        /** Connects again at once (new address, new key, network back). */
        fun reconnect(ctx: Context) {
            if (running) ctx.startService(Intent(ctx, RemoteService::class.java).setAction(ACTION_RECONNECT))
        }

        /** Allows or refuses a PC that asked for access. */
        fun answer(ctx: Context, pcId: String, allow: Boolean) {
            ctx.startService(Intent(ctx, RemoteService::class.java).setAction(ACTION_ANSWER).putExtra("pc", pcId).putExtra("allow", allow))
        }
    }

    private val main = Handler(Looper.getMainLooper())
    @Volatile private var stopped = false
    @Volatile private var control: SSLSocket? = null
    private val sendLock = Any()
    private val wakeSignal = Object()
    @Volatile private var woken = false
    private var netCallback: ConnectivityManager.NetworkCallback? = null
    @Volatile private var network: Network? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null
    private var lastAutoTcp = 0L
    private var lastTouch = 0L
    private var lastMaintain = 0L
    private var host = ""
    private var port = Remote.DEFAULT_PORT

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Fernzugriff", NotificationManager.IMPORTANCE_LOW))
        nm.createNotificationChannel(NotificationChannel(CHANNEL_ASK, "Fernzugriff: Anfragen von PCs", NotificationManager.IMPORTANCE_HIGH))
        val n = notification("Startet …")
        if (Build.VERSION.SDK_INT >= 34) startForeground(NOTIFICATION_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        else startForeground(NOTIFICATION_ID, n)
        running = true
        val pm = getSystemService(PowerManager::class.java)
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "DroidLink:remote").apply { setReferenceCounted(false) }
        @Suppress("DEPRECATION")
        wifiLock = getSystemService(WifiManager::class.java).createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "DroidLink:remote").apply { setReferenceCounted(false) }
        watchNetwork()
        thread(name = "remote") { loop() }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                Remote.setEnabled(this, false)
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_ANSWER -> {
                val pc = intent.getStringExtra("pc") ?: return START_STICKY
                val allow = intent.getBooleanExtra("allow", false)
                thread { send(if (allow) "ALLOW $pc" else "DENY $pc") }
                getSystemService(NotificationManager::class.java).cancel(askId(pc))
                main.post { Remote.asks.removeAll { it.pcId == pc } }
            }
            ACTION_RECONNECT -> {
                runCatching { control?.close() }
                wake()
            }
        }
        return START_STICKY
    }

    override fun onDestroy() {
        stopped = true
        running = false
        runCatching { control?.close() }
        wake()
        netCallback?.let { runCatching { getSystemService(ConnectivityManager::class.java).unregisterNetworkCallback(it) } }
        wakeLock?.release()
        wifiLock?.release()
        Remote.connected = false
        Remote.pendingCode = ""
        Remote.status = "Aus"
        main.post { Remote.asks.clear() }
        super.onDestroy()
    }

    // ------------------------------------------------------------ connection to the server

    private fun loop() {
        var delay = 2000L
        while (!stopped) {
            val server = Remote.server(this)
            if (server.isBlank()) {
                setStatus("Keine Server-Adresse eingetragen.")
                sleepUnlessWoken(60000)
                continue
            }
            checkAdbTcp()
            val (h, p) = Remote.parse(server)
            host = h
            port = p
            var wasConnected = false
            try {
                wasConnected = session()
            } catch (e: Exception) {
                if (!stopped) {
                    Remote.error = message(e)
                    Log.i(TAG, "Fernzugriff: ${e.message}")
                }
            }
            Remote.connected = false
            if (stopped) break
            if (wasConnected) delay = 2000L
            setStatus(if (Remote.error.isNotBlank()) "Keine Verbindung: ${Remote.error}" else "Getrennt – verbinde gleich neu …")
            if (sleepUnlessWoken(delay)) delay = 2000L else delay = (delay * 2).coerceAtMost(60000L)
        }
    }

    /** One connection to the server; returns when it ends. True if the server had accepted the phone. */
    private fun session(): Boolean {
        setStatus("Verbinde mit $host …")
        val s = Remote.connect(this, host, port, 15000)
        control = s
        var accepted = false
        try {
            s.soTimeout = 150_000 // the server pings every 45 s
            val input = BufferedInputStream(s.inputStream)
            send("PHONE 1 ${Remote.id(this)} ${Remote.secret(this)} ${StreamService.deviceName(this)}")
            while (!stopped) {
                val line = Remote.readLine(input) ?: throw IOException("Der Server hat die Verbindung beendet.")
                val p = line.split(' ')
                when (p[0]) {
                    "OK" -> {
                        accepted = true
                        Remote.connected = true
                        Remote.pendingCode = ""
                        Remote.error = ""
                        setStatus("Verbunden mit $host" + if (Remote.adbTcp) "" else " – ADB über TCP ist aus!")
                    }
                    "PENDING" -> {
                        Remote.pendingCode = p.getOrElse(1) { "" }
                        setStatus("Wartet auf Freigabe am Server – Code ${Remote.pendingCode}")
                    }
                    "PING" -> {
                        send("PONG")
                        // Long connections: keep ADB over TCP and the app's key alive now and then.
                        val now = SystemClock.elapsedRealtime()
                        if (now - lastMaintain > 6 * 3600_000L) {
                            lastMaintain = now
                            thread { checkAdbTcp() }
                        }
                    }
                    "OPEN" -> p.getOrNull(1)?.let { sid -> thread(name = "remote-stream") { openStream(sid) } }
                    "ASK" -> if (p.size >= 3) ask(p[1], p[2], Remote.rest(line, 3), false)
                    "ASKDESK" -> if (p.size >= 3) ask(p[1], p[2], Remote.rest(line, 3), true)
                    "ERR" -> throw IOException(Remote.rest(line, 1))
                }
            }
        } finally {
            control = null
            runCatching { s.close() }
            Remote.pendingCode = ""
        }
        return accepted
    }

    private fun send(line: String) {
        synchronized(sendLock) {
            val s = control ?: return
            try {
                Remote.writeLine(s.outputStream, line)
            } catch (e: Exception) {
                runCatching { s.close() }
            }
        }
    }

    /** The server wants an ADB connection: adbd on 127.0.0.1:5555 ↔ a new data connection to the server. */
    private fun openStream(sid: String) {
        val local = try {
            Socket().apply {
                connect(InetSocketAddress("127.0.0.1", Remote.ADB_PORT), 3000)
                tcpNoDelay = true
            }
        } catch (e: Exception) {
            Remote.adbTcp = false
            send("FAIL $sid ADB über TCP ist am Handy aus – in der DroidLink-App „ADB über TCP einschalten“ (nach jedem Neustart nötig).")
            setStatus("Verbunden mit $host – ADB über TCP ist aus!")
            thread { checkAdbTcp() } // switches it on again if the app may (paired, Wi-Fi)
            return
        }
        Remote.adbTcp = true
        var remote: SSLSocket? = null
        try {
            val r = Remote.connect(this, host, port, 15000)
            remote = r
            Remote.writeLine(r.outputStream, "DATA 1 ${Remote.id(this)} ${Remote.secret(this)} $sid")
            val ok = Remote.readLine(r.inputStream)
            if (ok != "OK") throw IOException(ok ?: "keine Antwort")
            r.soTimeout = 0
        } catch (e: Exception) {
            Log.i(TAG, "Datenverbindung: ${e.message}")
            send("FAIL $sid Datenverbindung vom Handy zum Server: ${e.message}")
            runCatching { local.close() }
            runCatching { remote?.close() }
            return
        }
        sessionStarted()
        relay(local, remote!!) { sessionEnded() }
    }

    private fun relay(a: Socket, b: Socket, done: () -> Unit) {
        val ended = AtomicBoolean(false)
        val end = {
            if (ended.compareAndSet(false, true)) {
                runCatching { a.close() }
                runCatching { b.close() }
                done()
            }
        }
        thread(name = "relay") { copy(a.getInputStream(), b.getOutputStream()); end() }
        thread(name = "relay") { copy(b.getInputStream(), a.getOutputStream()); end() }
    }

    private fun copy(from: InputStream, to: OutputStream) {
        val buf = ByteArray(65536)
        try {
            while (true) {
                val n = from.read(buf)
                if (n < 0) break
                to.write(buf, 0, n)
            }
        } catch (_: Exception) {
        }
    }

    // While ADB connections run: CPU and Wi-Fi stay awake (big APKs and OBBs).
    @SuppressLint("WakelockTimeout")
    private fun sessionStarted() = main.post {
        Remote.sessions++
        if (Remote.sessions == 1) {
            wakeLock?.acquire()
            wifiLock?.acquire()
        }
        updateNotification()
    }

    private fun sessionEnded() = main.post {
        Remote.sessions = (Remote.sessions - 1).coerceAtLeast(0)
        if (Remote.sessions == 0) {
            if (wakeLock?.isHeld == true) wakeLock?.release()
            if (wifiLock?.isHeld == true) wifiLock?.release()
        }
        updateNotification()
    }

    // ------------------------------------------------------------ ADB over TCP

    /** After a restart port 5555 is closed again: switch it on by itself if possible (paired app, Wi-Fi). */
    @Synchronized
    private fun checkAdbTcp() {
        val open = Remote.adbTcpOpen()
        Remote.adbTcp = open
        val now = SystemClock.elapsedRealtime()
        if (open) {
            // Use the key now and then so that Android keeps the authorization (expires after 7 days unused).
            if (Remote.trusted(this) && (lastTouch == 0L || now - lastTouch > 24 * 3600_000L)) {
                lastTouch = now
                runCatching { SelfAdb.touch(this) }
            }
            return
        }
        if (!Remote.trusted(this) || !SelfAdb.onWifi(this) || lastAutoTcp != 0L && now - lastAutoTcp < 5 * 60_000L) return
        lastAutoTcp = now
        setStatus("Schalte ADB über TCP ein …")
        try {
            val note = SelfAdb.enableTcp(this)
            Log.i(TAG, note)
        } catch (e: Exception) {
            Remote.error = "ADB über TCP: ${message(e)}"
        }
        Remote.adbTcp = Remote.adbTcpOpen()
    }

    // ------------------------------------------------------------ PCs asking for access

    private fun askId(pc: String) = 100 + (pc.hashCode() and 0xFFFF)

    private fun ask(pc: String, code: String, name: String, desk: Boolean) {
        main.post {
            if (Remote.asks.none { it.pcId == pc }) Remote.asks.add(Remote.Ask(pc, code, name, desk))
        }
        fun action(allow: Boolean) = PendingIntent.getService(
            this, askId(pc) * 2 + if (allow) 1 else 0,
            Intent(this, RemoteService::class.java).setAction(ACTION_ANSWER).putExtra("pc", pc).putExtra("allow", allow),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val n = NotificationCompat.Builder(this, CHANNEL_ASK)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(if (desk) "PC „$name“ möchte sich für „PC steuern“ anmelden" else "PC „$name“ möchte auf dieses Handy zugreifen")
            .setContentText("Code $code – nur erlauben, wenn du das gerade selbst machst.")
            .setStyle(NotificationCompat.BigTextStyle().bigText(
                if (desk) "„$name“ möchte über den Fernzugriff-Server erreichbar sein, damit du ihn unterwegs mit diesem Handy steuern kannst. " +
                    "Code $code muss am PC stehen (DroidLink.exe, Reiter „PC freigeben“). Damit gehört der PC zu diesem Handy, auch für den Fernzugriff."
                else "Über den Fernzugriff-Server möchte „$name“ ADB auf diesem Handy nutzen. Code $code muss am PC stehen. " +
                    "Danach fragt Android noch „USB-Debugging zulassen?“."
            ))
            .setContentIntent(openApp())
            .addAction(0, "Erlauben", action(true))
            .addAction(0, "Ablehnen", action(false))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .build()
        getSystemService(NotificationManager::class.java).notify(askId(pc), n)
    }

    // ------------------------------------------------------------ network changes

    /** A new default network (Wi-Fi ↔ mobile) breaks the old connection: connect again at once. */
    private fun watchNetwork() {
        val cm = getSystemService(ConnectivityManager::class.java)
        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(n: Network) {
                val old = network
                network = n
                if (old != null && old != n) {
                    runCatching { control?.close() }
                }
                wake()
            }

            override fun onLost(n: Network) {
                if (n == network) network = null
            }
        }
        runCatching { cm.registerDefaultNetworkCallback(cb) }
        netCallback = cb
    }

    private fun wake() {
        synchronized(wakeSignal) {
            woken = true
            wakeSignal.notifyAll()
        }
    }

    /** Waits up to [ms]; true if woken early (network change, reconnect). */
    private fun sleepUnlessWoken(ms: Long): Boolean {
        synchronized(wakeSignal) {
            if (!woken) wakeSignal.wait(ms)
            val w = woken
            woken = false
            return w
        }
    }

    // ------------------------------------------------------------ status

    private fun message(e: Exception): String = when (e) {
        is java.net.UnknownHostException -> "Adresse $host nicht gefunden (Internet?)."
        is java.net.ConnectException -> "Server $host:$port nicht erreichbar (läuft er? Port freigegeben?)."
        is java.net.SocketTimeoutException -> "Zeitüberschreitung bei $host:$port."
        is javax.net.ssl.SSLException -> if (Remote.keyChanged) "Der Server hat einen anderen Schlüssel als beim ersten Mal." else "TLS: ${e.message}"
        else -> e.message ?: e.javaClass.simpleName
    }

    private fun setStatus(text: String) {
        Remote.status = text
        updateNotification()
    }

    private fun updateNotification() {
        if (stopped) return
        runCatching { getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, notification(Remote.status)) }
    }

    private fun openApp() = PendingIntent.getActivity(
        this, 0, Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
        PendingIntent.FLAG_IMMUTABLE,
    )

    private fun notification(text: String): Notification {
        val stop = PendingIntent.getService(
            this, 1, Intent(this, RemoteService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE,
        )
        val sessions = Remote.sessions
        return NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(if (sessions > 0) "Fernzugriff: $sessions ADB-Verbindung(en)" else "Fernzugriff")
            .setContentText(text)
            .setContentIntent(openApp())
            .addAction(0, "Beenden", stop)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .build()
    }
}

/** Starts the remote access again after a restart of the phone and after an update of the app. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED && intent.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        if (Remote.enabled(ctx)) runCatching { RemoteService.start(ctx) }
    }
}

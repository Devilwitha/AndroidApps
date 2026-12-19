package com.bollshii.droidlink

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.provider.Settings
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.RemoteInput
import io.github.muntashirakon.adb.AbsAdbConnectionManager
import io.github.muntashirakon.adb.AdbAuthenticationFailedException
import io.github.muntashirakon.adb.AdbPairingRequiredException
import io.github.muntashirakon.adb.AdbStream
import io.github.muntashirakon.adb.android.AdbMdns
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.math.BigInteger
import java.security.KeyFactory
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.PrivateKey
import java.security.SecureRandom
import java.security.Signature
import java.security.cert.Certificate
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.security.spec.PKCS8EncodedKeySpec
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/**
 * The app as ADB client of its own phone (libadb-android): pairs once with "wireless debugging" (pairing code), and
 * then switches adbd to ADB over TCP on port 5555 by itself – what `adb tcpip 5555` does from a PC. Port 5555 stays
 * open until the phone restarts, also on mobile data; the remote access joins the server's ADB connections to it.
 */
object SelfAdb {
    private const val TAG = "DroidLink"
    private const val CHANNEL = "pair"
    private const val NOTIFICATION_ID = 11
    const val KEY_CODE = "code"

    /** The app's own key was not paired with this phone yet. */
    class NeedsPairing : IOException("DroidLink ist noch nicht mit dem Drahtlosen Debugging gekoppelt.")

    private class Manager(ctx: Context) : AbsAdbConnectionManager() {
        private val key: PrivateKey
        private val cert: X509Certificate

        init {
            setApi(Build.VERSION.SDK_INT)
            setTimeout(15, TimeUnit.SECONDS)
            val kf = File(ctx.filesDir, "adb-key.pk8")
            val cf = File(ctx.filesDir, "adb-cert.der")
            var k: PrivateKey? = null
            var c: X509Certificate? = null
            if (kf.exists() && cf.exists()) runCatching {
                k = KeyFactory.getInstance("RSA").generatePrivate(PKCS8EncodedKeySpec(kf.readBytes()))
                c = CertificateFactory.getInstance("X.509").generateCertificate(ByteArrayInputStream(cf.readBytes())) as X509Certificate
            }
            if (k == null || c == null) {
                val kp = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
                k = kp.private
                c = selfSigned(kp, "DroidLink")
                kf.writeBytes(kp.private.encoded)
                cf.writeBytes(c!!.encoded)
            }
            key = k!!
            cert = c!!
        }

        override fun getPrivateKey(): PrivateKey = key
        override fun getCertificate(): Certificate = cert
        override fun getDeviceName(): String = "DroidLink"
    }

    private var manager: Manager? = null

    @Synchronized
    private fun manager(ctx: Context): Manager = manager ?: Manager(ctx.applicationContext).also { manager = it }

    fun canWriteSecure(ctx: Context) =
        ctx.checkSelfPermission(Manifest.permission.WRITE_SECURE_SETTINGS) == PackageManager.PERMISSION_GRANTED

    fun wifiDebugOn(ctx: Context) = Settings.Global.getInt(ctx.contentResolver, "adb_wifi_enabled", 0) == 1

    /** Wireless debugging only works while the phone is in a Wi-Fi. */
    @Suppress("DEPRECATION")
    fun onWifi(ctx: Context): Boolean {
        val cm = ctx.getSystemService(ConnectivityManager::class.java)
        return cm.allNetworks.any { cm.getNetworkCapabilities(it)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true }
    }

    /** Address of a wireless debugging service of this phone (mDNS), or null. */
    private fun discover(ctx: Context, type: String, timeoutMs: Long): Pair<String, Int>? {
        val latch = CountDownLatch(1)
        var found: Pair<String, Int>? = null
        val mdns = AdbMdns(ctx, type) { host, port ->
            if (host != null && port > 0 && found == null) {
                found = (host.hostAddress ?: "127.0.0.1") to port
                latch.countDown()
            }
        }
        mdns.start()
        try {
            latch.await(timeoutMs, TimeUnit.MILLISECONDS)
        } finally {
            mdns.stop()
        }
        return found
    }

    /**
     * Pairs with this phone's wireless debugging. The dialog "Pair device with pairing code" must be open in the
     * developer options; the 6-digit code is shown there.
     */
    @Synchronized
    fun pair(ctx: Context, code: String) {
        val digits = code.filter { it.isDigit() }
        if (digits.length != 6) throw IOException("Der Kopplungscode hat 6 Ziffern.")
        if (!onWifi(ctx)) throw IOException("Kein WLAN – Drahtloses Debugging braucht ein WLAN (auch ein Hotspot geht).")
        val (host, port) = discover(ctx, AdbMdns.SERVICE_TYPE_TLS_PAIRING, 15000)
            ?: throw IOException("Kein offener Kopplungsdialog gefunden. Unter Drahtloses Debugging „Gerät mit Kopplungscode koppeln“ öffnen und offen lassen.")
        Log.i(TAG, "Kopple mit $host:$port")
        val ok = try {
            manager(ctx).pair(host, port, digits)
        } catch (e: Exception) {
            throw IOException("Kopplung fehlgeschlagen (${e.message ?: e.javaClass.simpleName}) – Code richtig abgetippt?", e)
        }
        if (!ok) throw IOException("Kopplung fehlgeschlagen – Code richtig abgetippt?")
        Remote.setTrusted(ctx, true)
    }

    /**
     * Switches on ADB over TCP (port 5555) through the own wireless debugging connection. Needs the pairing (once) and
     * a Wi-Fi. With WRITE_SECURE_SETTINGS the app also switches wireless debugging on by itself.
     * Returns a short note for the user. Throws [NeedsPairing] if the phone does not know the app's key yet.
     */
    @Synchronized
    fun enableTcp(ctx: Context): String {
        if (Remote.adbTcpOpen()) return "ADB über TCP ist schon an."
        val m = manager(ctx)
        connectTls(ctx, m)
        try {
            // As the shell user: let the app switch wireless debugging itself next time (after a restart).
            if (!canWriteSecure(ctx)) shell(m, "pm grant ${ctx.packageName} ${Manifest.permission.WRITE_SECURE_SETTINGS}")
            val reply = read(m.openStream("tcpip:${Remote.ADB_PORT}"), 5000)
            Log.i(TAG, "tcpip: $reply")
        } finally {
            runCatching { m.disconnect() }
        }
        repeat(30) {
            if (Remote.adbTcpOpen()) {
                Remote.adbTcp = true
                return "✓ ADB über TCP ist an (bis zum nächsten Neustart)."
            }
            Thread.sleep(500)
        }
        throw IOException("adbd hat ADB über TCP nicht eingeschaltet.")
    }

    /** Shell commands as the shell user (like `adb shell`) through the app's own ADB connection. */
    class Shell internal constructor(private val m: AbsAdbConnectionManager, val via: String) {
        /** Output (stdout and stderr together) of [cmd]; waits at most [timeoutMs]. [cmd] must not end with `&`. */
        fun run(cmd: String, timeoutMs: Long = 15000): String = shell(m, cmd, timeoutMs)
    }

    /**
     * Connects to the own adbd – through ADB over TCP if port 5555 is open, else through wireless debugging, whose
     * port is found by mDNS (it changes with every restart) – and runs [block] with a shell. No new pairing: the app's
     * key is known to the phone. Throws [NeedsPairing] if it is not.
     */
    @Synchronized
    fun <T> withShell(ctx: Context, block: (Shell) -> T): T {
        val m = manager(ctx)
        var via: String? = null
        if (Remote.adbTcpOpen()) {
            runCatching { m.disconnect() }
            m.isThrowOnUnauthorised = true
            try {
                if (m.connect("127.0.0.1", Remote.ADB_PORT)) via = "tcp"
            } catch (e: Exception) {
                Log.i(TAG, "Port ${Remote.ADB_PORT}: ${e.message}")
                runCatching { m.disconnect() }
            }
        }
        if (via == null) {
            connectTls(ctx, m)
            via = "tls"
        }
        try {
            return block(Shell(m, via))
        } finally {
            runCatching { m.disconnect() }
        }
    }

    /**
     * Connects to the own wireless debugging. Needs the pairing (once) and a Wi-Fi; with WRITE_SECURE_SETTINGS the app
     * switches wireless debugging on by itself.
     */
    private fun connectTls(ctx: Context, m: Manager) {
        val cr = ctx.contentResolver
        if (canWriteSecure(ctx)) {
            runCatching { if (Settings.Global.getInt(cr, Settings.Global.ADB_ENABLED, 0) != 1) Settings.Global.putInt(cr, Settings.Global.ADB_ENABLED, 1) }
            if (!wifiDebugOn(ctx) && onWifi(ctx)) {
                runCatching { Settings.Global.putInt(cr, "adb_wifi_enabled", 1) }
                repeat(12) { if (!wifiDebugOn(ctx)) Thread.sleep(500) }
                Thread.sleep(1500) // adbd needs a moment to offer the service
            }
        }
        if (!wifiDebugOn(ctx)) {
            throw IOException(
                if (!onWifi(ctx)) "Kein WLAN: ADB über TCP lässt sich nur im WLAN einschalten (danach geht es auch mobil)."
                else "Drahtloses Debugging ist aus – in den Entwickleroptionen einschalten (bei einem neuen WLAN „Zulassen“ tippen)."
            )
        }
        runCatching { m.disconnect() }
        m.isThrowOnUnauthorised = true
        try {
            if (!m.connectTls(ctx, 20000)) throw IOException("Keine Verbindung zum eigenen ADB.")
        } catch (e: AdbPairingRequiredException) {
            Remote.setTrusted(ctx, false)
            throw NeedsPairing()
        } catch (e: AdbAuthenticationFailedException) {
            Remote.setTrusted(ctx, false)
            throw NeedsPairing()
        } catch (e: InterruptedException) {
            throw IOException("Drahtloses Debugging nicht gefunden (mDNS). Kurz aus- und wieder einschalten.")
        }
        Remote.setTrusted(ctx, true)
    }

    /** Pairing and then ADB over TCP, as one step (pairing code from the app or the notification). */
    fun pairAndEnable(ctx: Context, code: String): String {
        pair(ctx, code)
        return "✓ Gekoppelt. " + enableTcp(ctx)
    }

    /**
     * Confirms the app's key over ADB over TCP: Android asks "Allow debugging?" – with "Always allow" the app can switch
     * ADB over TCP on again after a restart (in a Wi-Fi). Alternative to the pairing when port 5555 is already open.
     */
    @Synchronized
    fun authorize(ctx: Context): Boolean {
        val m = manager(ctx)
        runCatching { m.disconnect() }
        m.isThrowOnUnauthorised = false
        m.setTimeout(90, TimeUnit.SECONDS)
        return try {
            val ok = m.connect("127.0.0.1", Remote.ADB_PORT)
            Remote.setTrusted(ctx, ok)
            ok
        } finally {
            runCatching { m.disconnect() }
            m.setTimeout(15, TimeUnit.SECONDS)
        }
    }

    /**
     * Uses the app's key now and then: Android forgets authorizations that were not used for 7 days. Without asking;
     * false if the phone does not accept the key any more.
     */
    @Synchronized
    fun touch(ctx: Context): Boolean {
        val m = manager(ctx)
        runCatching { m.disconnect() }
        m.isThrowOnUnauthorised = true
        return try {
            m.connect("127.0.0.1", Remote.ADB_PORT)
        } catch (e: AdbAuthenticationFailedException) {
            Remote.setTrusted(ctx, false)
            false
        } catch (e: Exception) {
            false
        } finally {
            runCatching { m.disconnect() }
        }
    }

    /**
     * Output of a shell command, up to an end mark that the command prints last. libadb 3.1.1 does not always report
     * the end of a stream (a CLSE that arrives while data is still queued leaves read() waiting), so waiting for the
     * end could last until the time is up.
     */
    private fun shell(m: AbsAdbConnectionManager, cmd: String, timeoutMs: Long = 15000): String {
        val mark = "__droidlink_end_${System.nanoTime()}__"
        val s = m.openStream("shell:$cmd ; echo $mark")
        val out = ByteArrayOutputStream()
        val done = CountDownLatch(1)
        thread(isDaemon = true) {
            runCatching {
                val input = s.openInputStream()
                val buf = ByteArray(8192)
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    val seen = synchronized(out) {
                        out.write(buf, 0, n)
                        out.toString("UTF-8").contains(mark)
                    }
                    if (seen) break
                }
            }
            done.countDown()
        }
        done.await(timeoutMs, TimeUnit.MILLISECONDS)
        runCatching { s.close() }
        return synchronized(out) { out.toString("UTF-8") }.substringBefore(mark).trim()
    }

    /** Everything the stream sends until adbd closes it (or the time is up). */
    private fun read(s: AdbStream, timeoutMs: Long): String {
        val out = ByteArrayOutputStream()
        val t = thread(isDaemon = true) {
            runCatching {
                s.openInputStream().use { input ->
                    val buf = ByteArray(4096)
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        synchronized(out) { out.write(buf, 0, n) }
                    }
                }
            }
        }
        t.join(timeoutMs)
        runCatching { s.close() }
        return synchronized(out) { out.toString("UTF-8").trim() }
    }

    // ------------------------------------------------------------ pairing code from the notification

    /**
     * Shows a notification with a text field for the pairing code. The developer options' pairing dialog closes when
     * another app comes to the front, so the code is typed into the notification while the dialog stays open.
     */
    fun showPairNotification(ctx: Context) {
        val nm = ctx.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Koppeln (Fernzugriff)", NotificationManager.IMPORTANCE_HIGH))
        val input = RemoteInput.Builder(KEY_CODE).setLabel("Kopplungscode (6 Ziffern)").build()
        val pi = PendingIntent.getBroadcast(
            ctx, 1, Intent(ctx, PairReceiver::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE,
        )
        val action = NotificationCompat.Action.Builder(R.drawable.ic_notification, "Code eingeben", pi).addRemoteInput(input).build()
        nm.notify(
            NOTIFICATION_ID,
            NotificationCompat.Builder(ctx, CHANNEL)
                .setSmallIcon(R.drawable.ic_notification)
                .setContentTitle("DroidLink koppeln")
                .setContentText("„Gerät mit Kopplungscode koppeln“ öffnen, dann den Code hier eingeben.")
                .setStyle(NotificationCompat.BigTextStyle().bigText(
                    "Entwickleroptionen → Drahtloses Debugging → „Gerät mit Kopplungscode koppeln“. Den Dialog offen lassen, " +
                        "Benachrichtigungen herunterziehen und hier „Code eingeben“."
                ))
                .addAction(action)
                .setOngoing(true)
                .build(),
        )
    }

    fun showResult(ctx: Context, text: String, ok: Boolean) {
        val nm = ctx.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Koppeln (Fernzugriff)", NotificationManager.IMPORTANCE_HIGH))
        nm.notify(
            NOTIFICATION_ID,
            NotificationCompat.Builder(ctx, CHANNEL)
                .setSmallIcon(R.drawable.ic_notification)
                .setContentTitle(if (ok) "DroidLink: ADB über TCP ist an" else "DroidLink: Koppeln fehlgeschlagen")
                .setContentText(text)
                .setStyle(NotificationCompat.BigTextStyle().bigText(text))
                .setTimeoutAfter(if (ok) 15000 else 120000)
                .build(),
        )
    }

    // ------------------------------------------------------------ self-signed certificate for the app's key

    /** Minimal X.509 v3 certificate (SHA256withRSA); adbd only looks at its public key. */
    fun selfSigned(kp: KeyPair, cn: String): X509Certificate {
        val algo = seq(oid(1, 2, 840, 113549, 1, 1, 11), byteArrayOf(0x05, 0x00))
        val name = seq(set(seq(oid(2, 5, 4, 3), tlv(0x0C, cn.toByteArray()))))
        val now = System.currentTimeMillis()
        val day = 86_400_000L
        val validity = seq(utc(now - day), utc(now + 20 * 365 * day))
        val serial = tlv(0x02, BigInteger(63, SecureRandom()).toByteArray())
        val tbs = seq(tlv(0xA0, tlv(0x02, byteArrayOf(2))), serial, algo, name, validity, name, kp.public.encoded)
        val sig = Signature.getInstance("SHA256withRSA").run { initSign(kp.private); update(tbs); sign() }
        val der = seq(tbs, algo, tlv(0x03, byteArrayOf(0) + sig))
        return CertificateFactory.getInstance("X.509").generateCertificate(ByteArrayInputStream(der)) as X509Certificate
    }

    private fun tlv(tag: Int, value: ByteArray): ByteArray {
        val len = value.size
        val head = when {
            len < 0x80 -> byteArrayOf(tag.toByte(), len.toByte())
            len < 0x100 -> byteArrayOf(tag.toByte(), 0x81.toByte(), len.toByte())
            else -> byteArrayOf(tag.toByte(), 0x82.toByte(), (len shr 8).toByte(), len.toByte())
        }
        return head + value
    }

    private fun seq(vararg parts: ByteArray) = tlv(0x30, parts.fold(ByteArray(0)) { a, b -> a + b })
    private fun set(vararg parts: ByteArray) = tlv(0x31, parts.fold(ByteArray(0)) { a, b -> a + b })

    private fun oid(vararg arcs: Int): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(arcs[0] * 40 + arcs[1])
        for (arc in arcs.drop(2)) {
            var v = arc
            val stack = ArrayList<Int>()
            stack.add(v and 0x7F)
            v = v shr 7
            while (v > 0) {
                stack.add(0x80 or (v and 0x7F))
                v = v shr 7
            }
            for (b in stack.reversed()) out.write(b)
        }
        return tlv(0x06, out.toByteArray())
    }

    private fun utc(ms: Long): ByteArray {
        val f = SimpleDateFormat("yyMMddHHmmss'Z'", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }
        return tlv(0x17, f.format(Date(ms)).toByteArray())
    }
}

/** Pairing code typed into the notification: pairs and switches on ADB over TCP. */
open class PairReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        val code = RemoteInput.getResultsFromIntent(intent)?.getCharSequence(SelfAdb.KEY_CODE)?.toString()
            ?: intent.getStringExtra(SelfAdb.KEY_CODE) ?: return
        val app = ctx.applicationContext
        val pending = goAsync()
        thread {
            try {
                val text = SelfAdb.pairAndEnable(app, code)
                SelfAdb.showResult(app, text, true)
                if (Remote.enabled(app)) runCatching { RemoteService.start(app) }
            } catch (e: Exception) {
                SelfAdb.showResult(app, e.message ?: e.javaClass.simpleName, false)
            } finally {
                pending.finish()
            }
        }
    }
}

/** The same from `adb shell am broadcast … --es code 123456` (CI test); only the shell user may send it (permission DUMP). */
class ShellPairReceiver : PairReceiver()

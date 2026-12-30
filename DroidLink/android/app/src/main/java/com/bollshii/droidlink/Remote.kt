package com.bollshii.droidlink

import android.annotation.SuppressLint
import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.X509TrustManager

/**
 * Remote access ("Fernzugriff"): the phone keeps a connection to the user's server (DroidLink.exe --hub on a PC that
 * is always on) and joins every ADB connection the server asks for to its own adbd on 127.0.0.1:5555. The protocol is
 * described in DroidLink/windows/Remote.cs; the approval code is computed the same way there.
 */
object Remote {
    const val DEFAULT_PORT = 47800
    const val ADB_PORT = 5555
    private const val CODE_CHARS = "23456789ABCDEFGHJKLMNPQRSTUVWXYZ"

    // ---- state for the UI (written by RemoteService)
    var status by mutableStateOf("")
    var connected by mutableStateOf(false)
    var pendingCode by mutableStateOf("")
    var error by mutableStateOf("")
    var adbTcp by mutableStateOf(false)
    var sessions by mutableIntStateOf(0)
    var keyChanged by mutableStateOf(false)
    /** Counts changes of address and on/off, so the UI also shows settings that came by intent while it was open. */
    var settingsVersion by mutableIntStateOf(0)
    /** PCs that ask for access (also shown as notifications). Only changed on the main thread. */
    val asks = mutableStateListOf<Ask>()

    /** [desk]: the PC wants to offer "PC steuern" (ASKDESK), otherwise it wants ADB on this phone (ASK). */
    data class Ask(val pcId: String, val code: String, val name: String, val desk: Boolean = false)

    // ---- settings
    private fun prefs(ctx: Context) = ctx.getSharedPreferences("remote", Context.MODE_PRIVATE)

    private fun stored(ctx: Context, key: String, bytes: Int): String =
        prefs(ctx).getString(key, null) ?: randomHex(bytes).also { prefs(ctx).edit().putString(key, it).apply() }

    /** Random id and secret of this phone, made once; the server only keeps the secret's SHA-256. */
    fun id(ctx: Context) = stored(ctx, "id", 8)
    fun secret(ctx: Context) = stored(ctx, "secret", 16)
    fun myCode(ctx: Context) = code(id(ctx), secret(ctx))

    fun server(ctx: Context): String = prefs(ctx).getString("server", "") ?: ""
    fun enabled(ctx: Context) = prefs(ctx).getBoolean("enabled", false)
    fun pin(ctx: Context): String = prefs(ctx).getString("pin", "") ?: ""
    /** The own adbd trusts the app's key (paired or "always allow"), so the app can switch on ADB over TCP itself. */
    fun trusted(ctx: Context) = prefs(ctx).getBoolean("adbTrusted", false)

    /** Saves the server address; "host:port#AB12CD34" also pins the start of the server's key. A new address forgets the old key. */
    fun setServer(ctx: Context, address: String) {
        val a = address.trim()
        val hash = a.indexOf('#')
        val server = if (hash >= 0) a.substring(0, hash).trim() else a
        val pin = if (hash >= 0) a.substring(hash + 1).uppercase().filter { it.isLetterOrDigit() } else null
        val e = prefs(ctx).edit()
        if (server != server(ctx)) e.putString("pin", "")
        if (pin != null) e.putString("pin", pin)
        e.putString("server", server).apply()
        settingsVersion++
    }

    fun setEnabled(ctx: Context, on: Boolean) {
        prefs(ctx).edit().putBoolean("enabled", on).apply()
        settingsVersion++
    }
    fun setPin(ctx: Context, fp: String) = prefs(ctx).edit().putString("pin", fp).apply()
    fun setTrusted(ctx: Context, on: Boolean) = prefs(ctx).edit().putBoolean("adbTrusted", on).apply()

    // ---- helpers shared with the server (Remote.cs)

    fun hex(b: ByteArray) = b.joinToString("") { "%02x".format(it) }
    fun sha256(b: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").digest(b)

    fun randomHex(bytes: Int) = hex(ByteArray(bytes).also { SecureRandom().nextBytes(it) })

    /** Approval code: 6 characters from SHA-256("id:secret"), shown as "ABC-DEF". */
    fun code(id: String, secret: String): String {
        val h = sha256("$id:$secret".toByteArray())
        val sb = StringBuilder()
        for (i in 0 until 6) {
            if (i == 3) sb.append('-')
            sb.append(CODE_CHARS[h[i].toInt() and 31])
        }
        return sb.toString()
    }

    /** "AB12 CD34 EF56 7890" – the start of a key fingerprint for people to compare. */
    fun shortFingerprint(fp: String) = fp.take(16).chunked(4).joinToString(" ")

    /** "host", "host:port", "[v6]:port" → host and port. */
    fun parse(address: String): Pair<String, Int> {
        val a = address.trim().substringBefore('#').trim()
        val colon = a.lastIndexOf(':')
        val bracket = a.startsWith("[")
        if (colon > 0 && (a.indexOf(':') == colon || bracket && colon > a.indexOf(']'))) {
            a.substring(colon + 1).toIntOrNull()?.let { return a.substring(0, colon).trim('[', ']') to it }
        }
        return a.trim('[', ']') to DEFAULT_PORT
    }

    /** One protocol line, read byte by byte so that no raw data after it is taken from the stream. */
    fun readLine(input: InputStream): String? {
        val b = java.io.ByteArrayOutputStream()
        while (true) {
            val c = input.read()
            if (c < 0) return if (b.size() > 0) b.toString("UTF-8") else null
            if (c == '\n'.code) break
            if (c != '\r'.code) b.write(c)
            if (b.size() > 4096) throw IOException("Zeile zu lang")
        }
        return b.toString("UTF-8")
    }

    fun writeLine(out: OutputStream, line: String) {
        out.write((line.replace('\n', ' ').replace('\r', ' ') + "\n").toByteArray())
        out.flush()
    }

    fun rest(line: String, fields: Int): String {
        var i = 0
        repeat(fields) {
            i = line.indexOf(' ', i)
            if (i < 0) return ""
            i++
        }
        return line.substring(i).trim()
    }

    /** Is adbd listening on 127.0.0.1:5555 (ADB over TCP, what `adb tcpip 5555` switches on)? */
    fun adbTcpOpen(): Boolean = try {
        Socket().use { it.connect(InetSocketAddress("127.0.0.1", ADB_PORT), 700) }
        true
    } catch (_: Exception) {
        false
    }

    /**
     * TLS connection to the server. Its self-signed key is pinned: on the first contact it is remembered (or checked
     * against the start the user entered), afterwards a different key is refused.
     */
    fun connect(ctx: Context, host: String, port: Int, timeoutMs: Int): SSLSocket {
        val tm = PinningTrustManager(ctx)
        val tls = SSLContext.getInstance("TLS").apply { init(null, arrayOf(tm), null) }
        val raw = Socket()
        try {
            raw.connect(InetSocketAddress(host, port), timeoutMs)
            raw.tcpNoDelay = true
            raw.soTimeout = timeoutMs
            val s = tls.socketFactory.createSocket(raw, host, port, true) as SSLSocket
            s.startHandshake()
            return s
        } catch (e: Exception) {
            runCatching { raw.close() }
            throw e
        }
    }

    @SuppressLint("CustomX509TrustManager")
    private class PinningTrustManager(private val ctx: Context) : X509TrustManager {
            override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) {
                throw CertificateException()
            }

            override fun checkServerTrusted(chain: Array<out X509Certificate>, authType: String?) {
                val fp = hex(sha256(chain[0].encoded)).uppercase()
                val pin = pin(ctx)
                if (pin.isNotEmpty() && !fp.startsWith(pin)) {
                    keyChanged = true
                    throw CertificateException("Der Server hat einen anderen Schlüssel als beim ersten Mal.")
                }
                keyChanged = false
                if (pin != fp) setPin(ctx, fp)
            }

            override fun getAcceptedIssuers(): Array<X509Certificate> = arrayOf()
    }
}

package com.bollshii.droidlink

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.net.ConnectivityManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.io.BufferedInputStream
import java.io.DataInputStream
import java.io.EOFException
import java.io.IOException
import java.io.OutputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException
import java.security.cert.X509Certificate
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.X509TrustManager
import kotlin.concurrent.thread

/**
 * "PC steuern": the connection to a PC (DroidLink.exe --share, protocol in DeskProtocol.kt / Desk.cs). Directly in
 * the network or through the remote access server; TLS with the PC's own key, which is pinned at the first pairing
 * (PIN shown on the PC). Pictures go to [DeskView], the PC's sound to an AudioTrack. Runs on in the background while
 * the sound is on ([DeskService]).
 */
object Desk {
    private const val TAG = "DroidLink"

    enum class State { IDLE, CONNECTING, PIN, CONNECTED, ERROR }

    /** A PC: address in the network ("host" or "host:port") or its id at the remote access server. */
    data class Target(val name: String, val address: String? = null, val hubId: String? = null, val deskId: String? = null) {
        val viaHub get() = address == null && hubId != null
    }

    /** Picture quality: longer edge (0 = full), JPEG quality, frames per second. */
    data class Preset(val label: String, val edge: Int, val quality: Int, val fps: Int)

    val presets = listOf(
        Preset("Sparsam", 960, 50, 15),
        Preset("Normal", 1440, 70, 30),
        Preset("Scharf", 0, 85, 30),
        Preset("Flüssig", 1280, 60, 60),
    )

    // ---- state for the UI (Compose); only changed on the main thread
    var state by mutableStateOf(State.IDLE)
        private set
    var target by mutableStateOf<Target?>(null)
        private set
    var status by mutableStateOf("")
        private set
    var error by mutableStateOf("")
        private set
    var pinTries by mutableIntStateOf(0)
        private set
    var infoCode by mutableIntStateOf(0)
        private set
    var infoText by mutableStateOf("")
        private set
    var soundNote by mutableStateOf("")
        private set
    var pcName by mutableStateOf("")
        private set
    var monitor by mutableIntStateOf(0)
        private set
    var monitors by mutableIntStateOf(1)
        private set
    var preset by mutableIntStateOf(1)
        private set
    var codec by mutableIntStateOf(DeskProtocol.CODEC_OFF)
        private set
    var keyChanged by mutableStateOf(false)
        private set

    // ---- for the view (any thread)
    val frames = FrameBuffer()
    @Volatile var view: DeskView? = null
    @Volatile var cursorX = 0.5f
    @Volatile var cursorY = 0.5f
    @Volatile var cursorVisible = false
    @Volatile var screenW = 0
    @Volatile var screenH = 0

    private val main by lazy { Handler(Looper.getMainLooper()) }
    @Volatile private var session: Session? = null
    @Volatile private var visible = true

    private fun ui(block: () -> Unit) = main.post(block)

    val running get() = state == State.CONNECTING || state == State.PIN || state == State.CONNECTED

    /** Connects to [t]; an existing connection to another PC ends. */
    fun connect(ctx: Context, t: Target) {
        val app = ctx.applicationContext
        session?.close()
        target = t
        state = State.CONNECTING
        error = ""
        status = "Verbinde mit ${t.name} …"
        infoCode = 0
        infoText = ""
        soundNote = ""
        keyChanged = false
        preset = DeskStore.preset(app, t.viaHub)
        codec = DeskStore.codec(app, t.viaHub)
        monitor = 0
        frames.clear() // no old picture (perhaps of another PC) until the first new one
        val s = Session(app, t)
        session = s
        DeskService.start(app)
        thread(name = "desk") { s.run() }
    }

    /** Ends the connection; [lock] locks the PC first. */
    fun disconnect(ctx: Context, lock: Boolean = false) {
        val s = session
        session = null
        if (s != null) {
            if (lock) s.send(DeskProtocol.action(DeskProtocol.ACTION_LOCK))
            thread { if (lock) Thread.sleep(300); s.close() }
        }
        state = State.IDLE
        status = ""
        DeskService.stop(ctx.applicationContext)
    }

    fun submitPin(pin: String) {
        session?.pins?.offer(pin.filter { it.isDigit() })
        state = State.CONNECTING
        status = "Prüfe die PIN …"
    }

    fun send(msg: ByteArray) {
        session?.send(msg)
    }

    /** The viewer is shown or hidden: without a viewer no pictures are sent (the sound goes on). */
    fun setVisible(on: Boolean) {
        visible = on
        session?.sendConfig()
    }

    fun setPreset(ctx: Context, p: Int) {
        preset = p
        target?.let { DeskStore.setPreset(ctx, it.viaHub, p) }
        session?.sendConfig()
    }

    fun setCodec(ctx: Context, c: Int) {
        codec = c
        if (c == DeskProtocol.CODEC_OFF) soundNote = ""
        target?.let { DeskStore.setCodec(ctx, it.viaHub, c) }
        session?.sendConfig()
    }

    fun nextMonitor() {
        monitor = if (monitors <= 1) 0 else (monitor + 1) % monitors
        session?.sendConfig()
    }

    fun wakeScreen() = send(DeskProtocol.action(DeskProtocol.ACTION_CONSOLE))

    /** A new key at the PC was refused: forget the pairing so that the next connection pairs again with the PIN. */
    fun forgetKey(ctx: Context) {
        val t = target ?: return
        t.deskId?.let { DeskStore.byDesk(ctx, it) }?.let { DeskStore.forget(ctx, it.fp) }
        keyChanged = false
        connect(ctx, t)
    }

    // ------------------------------------------------------------ one connection (with reconnects)

    private class Session(val app: Context, var t: Target) {
        @Volatile var closed = false
        @Volatile var outer: Socket? = null
        @Volatile var inner: SSLSocket? = null
        @Volatile var bridge: Socket? = null

        /** Copies both ways between the loopback end [a] and the server connection [b] until one ends. */
        fun pipe(a: Socket, b: Socket) {
            val done = java.util.concurrent.atomic.AtomicBoolean(false)
            val end = {
                if (done.compareAndSet(false, true)) {
                    runCatching { a.close() }
                    runCatching { b.close() }
                }
            }
            fun copy(from: Socket, to: Socket) = thread(name = "desk-bridge") {
                val buf = ByteArray(65536)
                try {
                    val i = from.getInputStream()
                    val o = to.getOutputStream()
                    while (true) {
                        val n = i.read(buf)
                        if (n < 0) break
                        o.write(buf, 0, n)
                        o.flush()
                    }
                } catch (_: Exception) {
                }
                end()
            }
            copy(a, b)
            copy(b, a)
        }
        val queue = LinkedBlockingQueue<ByteArray>()
        val pins = LinkedBlockingQueue<String>(1)
        var audio: DeskAudio? = null
        var audioCodec = 0
        var deskId: String? = t.deskId

        fun send(msg: ByteArray) {
            if (!closed) queue.offer(msg)
        }

        fun sendConfig() {
            val p = presets[preset.coerceIn(0, presets.size - 1)]
            send(DeskProtocol.config(p.edge, p.quality, if (visible) p.fps else 0, codec, monitor))
            if (codec == DeskProtocol.CODEC_OFF) releaseAudio()
        }

        fun close() {
            closed = true
            pins.offer("")
            queue.offer(ByteArray(0))
            runCatching { inner?.close() }
            runCatching { bridge?.close() }
            runCatching { outer?.close() }
            releaseAudio()
        }

        @Synchronized
        fun releaseAudio() {
            audio?.release()
            audio = null
        }

        private fun mine() = session === this

        private fun post(block: () -> Unit) = ui { if (mine()) block() }

        fun run() {
            var attempts = 0
            var connected = false
            while (!closed) {
                try {
                    once { connected = true; attempts = 0 }
                    if (closed) break
                    throw IOException("Der PC hat die Verbindung beendet.")
                } catch (e: Exception) {
                    if (closed) break
                    val why = message(e)
                    Log.i(TAG, "PC steuern: $why")
                    runCatching { inner?.close() }
                    runCatching { bridge?.close() }
                    runCatching { outer?.close() }
                    if (!connected && t.address != null && t.hubId != null && e !is Refused) {
                        // not in this network (any more): the same PC through the remote access server
                        val hubTarget = t.copy(address = null)
                        t = hubTarget
                        post { target = hubTarget; status = "Im WLAN nicht erreichbar – über den Fernzugriff-Server …" }
                        continue
                    }
                    if (connected && attempts < 4 && e !is Refused) {
                        attempts++
                        post { state = State.CONNECTING; status = "Verbindung verloren – verbinde neu ($attempts) …" }
                        Thread.sleep(1500L * attempts)
                        continue
                    }
                    post {
                        state = State.ERROR
                        error = why
                        status = ""
                        DeskService.stop(app) // nothing runs any more; "Neu verbinden" starts it again
                    }
                    break
                }
            }
            releaseAudio()
        }

        /** One TLS connection: pairing, then messages until it ends. */
        private fun once(onConnected: () -> Unit) {
            val tls = SSLContext.getInstance("TLS").apply { init(null, arrayOf(AnyKey), null) }
            val s: SSLSocket
            if (t.viaHub) {
                val (h, p) = Remote.parse(Remote.server(app))
                if (h.isBlank()) throw Refused("Kein Fernzugriff-Server eingetragen (Karte „Fernzugriff“).")
                val o = Remote.connect(app, h, p, 15000)
                outer = o
                Remote.writeLine(o.outputStream, "DESK 1 ${Remote.id(app)} ${Remote.secret(app)} ${t.hubId}")
                val r = Remote.readLine(o.inputStream)
                if (r != "OK") throw Refused(r?.removePrefix("ERR")?.trim()?.ifBlank { null } ?: "Der Server antwortet nicht.")
                o.soTimeout = 0
                // The PC's TLS runs inside the server's. Not layered directly onto the server's SSLSocket (Android's
                // provider may take the raw socket's file descriptor and bypass the outer TLS), but through a
                // loopback pair: inner TLS ↔ 127.0.0.1 ↔ outer TLS.
                val loop = InetAddress.getLoopbackAddress()
                val local = java.net.ServerSocket(0, 1, loop).use { server ->
                    val a = Socket()
                    a.connect(InetSocketAddress(loop, server.localPort), 3000)
                    val b = server.accept()
                    bridge = b
                    pipe(b, o)
                    a
                }
                local.tcpNoDelay = true
                s = tls.socketFactory.createSocket(local, h, p, true) as SSLSocket
            } else {
                val (h, p) = parseAddress(t.address ?: "")
                val raw = Socket()
                outer = raw
                raw.connect(InetSocketAddress(h, p), 8000)
                raw.tcpNoDelay = true
                s = tls.socketFactory.createSocket(raw, h, p, true) as SSLSocket
            }
            inner = s
            s.soTimeout = 20000
            s.startHandshake()
            val fp = Remote.hex(Remote.sha256((s.session.peerCertificates[0] as X509Certificate).encoded)).uppercase()
            val pinned = deskId?.let { DeskStore.byDesk(app, it) }
            if (pinned != null && pinned.fp != fp) {
                post { keyChanged = true }
                throw Refused("Der PC hat einen anderen Schlüssel als beim Koppeln. Nur neu koppeln, wenn du DroidLink am PC neu eingerichtet hast.")
            }
            val known = DeskStore.byFp(app, fp)
            val input = DataInputStream(BufferedInputStream(s.inputStream, 65536))
            val out = s.outputStream
            Remote.writeLine(out, "DESK 1 ${Remote.id(app)} ${known?.token ?: "-"} ${StreamService.deviceName(app)}")
            while (true) {
                val line = Remote.readLine(input) ?: throw EOFException("Der PC hat die Verbindung beendet.")
                val p = line.split(' ')
                when (p[0]) {
                    "OK" -> {
                        if (p.size < 4) throw IOException("Unerwartete Antwort: $line")
                        val name = Remote.rest(line, 3)
                        deskId = p[1].lowercase()
                        DeskStore.save(
                            app, DeskStore.Pairing(
                                fp, p[1].lowercase(), p[2], name,
                                t.address ?: known?.address ?: "", t.hubId ?: known?.hubId ?: "", System.currentTimeMillis(),
                            )
                        )
                        post { pcName = name }
                        break
                    }
                    "PIN" -> {
                        val tries = p.getOrNull(1)?.toIntOrNull() ?: 0
                        post { state = State.PIN; pinTries = tries; status = "" }
                        s.soTimeout = 0
                        val pin = pins.poll(10, TimeUnit.MINUTES) ?: ""
                        if (closed || pin.isEmpty()) throw Refused("Abgebrochen.")
                        s.soTimeout = 20000
                        Remote.writeLine(out, "PIN $pin")
                    }
                    "ERR" -> throw Refused(Remote.rest(line, 1))
                    else -> throw IOException("Unerwartete Antwort: $line")
                }
            }
            onConnected()
            post { state = State.CONNECTED; status = if (t.viaHub) "über den Fernzugriff-Server" else "im WLAN"; DeskService.update(app) }
            Log.i(TAG, "PC steuern: verbunden mit ${t.name} (${if (t.viaHub) "Server" else t.address})")
            queue.clear()
            sendConfig()
            val writer = thread(name = "desk-write") { writeLoop(out) }
            try {
                readLoop(input)
            } finally {
                queue.offer(ByteArray(0))
                writer.join(1000)
            }
        }

        private fun writeLoop(out: OutputStream) {
            var lastPing = 0L
            var pingNo = 0
            try {
                while (!closed) {
                    val m = queue.poll(1, TimeUnit.SECONDS)
                    if (m != null && m.isEmpty()) return
                    if (m != null) out.write(m)
                    val now = SystemClock.elapsedRealtime()
                    if (now - lastPing > 5000) {
                        lastPing = now
                        pingSent = now
                        out.write(DeskProtocol.ping(++pingNo))
                    }
                    if (queue.isEmpty()) out.flush()
                }
            } catch (_: Exception) {
                runCatching { inner?.close() }
            }
        }

        @Volatile var pingSent = 0L

        private fun readLoop(input: DataInputStream) {
            var buf = ByteArray(256 * 1024)
            var bytes = 0L
            var frameCount = 0
            var statTime = SystemClock.elapsedRealtime()
            var firstFrame = true
            var playedLogged = false
            val opts = BitmapFactory.Options().apply { inMutable = true; inPreferredConfig = Bitmap.Config.ARGB_8888 }
            while (!closed) {
                val (type, p) = try {
                    DeskProtocol.read(input) ?: return
                } catch (e: SocketTimeoutException) {
                    throw IOException("Der PC antwortet nicht mehr.")
                }
                bytes += p.size + 5
                when (type) {
                    DeskProtocol.S_FRAME -> {
                        if (p.size < 12) continue
                        val seq = DeskProtocol.u32(p, 0)
                        val total = DeskProtocol.u32(p, 4)
                        val off = DeskProtocol.u32(p, 8)
                        if (total <= 0 || total > 32 * 1024 * 1024 || off + p.size - 12 > total) continue
                        if (buf.size < total) buf = ByteArray(total)
                        System.arraycopy(p, 12, buf, off, p.size - 12)
                        if (off + p.size - 12 == total) {
                            send(DeskProtocol.ack(seq)) // the PC may already send the next one while this one is drawn
                            opts.inBitmap = frames.spare()
                            val bmp = try {
                                BitmapFactory.decodeByteArray(buf, 0, total, opts)
                            } catch (_: IllegalArgumentException) {
                                opts.inBitmap = null // the spare does not fit (other size)
                                BitmapFactory.decodeByteArray(buf, 0, total, opts)
                            }
                            if (bmp != null) {
                                frames.publish(bmp)
                                frameCount++
                                view?.onFrame()
                                if (firstFrame) {
                                    firstFrame = false
                                    Log.i(TAG, "PC steuern: erstes Bild ${bmp.width}x${bmp.height}")
                                }
                            }
                        }
                    }
                    DeskProtocol.S_CURSOR -> if (p.size >= 5) {
                        cursorX = DeskProtocol.u16(p, 0) / 65535f
                        cursorY = DeskProtocol.u16(p, 2) / 65535f
                        cursorVisible = p[4].toInt() != 0
                        view?.onCursor()
                    }
                    DeskProtocol.S_SCREEN -> if (p.size >= 6) {
                        screenW = DeskProtocol.u16(p, 0)
                        screenH = DeskProtocol.u16(p, 2)
                        val mon = p[4].toInt() and 255
                        val count = p[5].toInt() and 255
                        post { monitor = mon; monitors = count.coerceAtLeast(1) }
                    }
                    DeskProtocol.S_INFO -> if (p.isNotEmpty()) {
                        val code = p[0].toInt() and 255
                        val text = String(p, 1, p.size - 1, Charsets.UTF_8)
                        Log.i(TAG, "PC steuern: Info $code $text")
                        post {
                            if (code == DeskProtocol.INFO_NO_SOUND) soundNote = text
                            else { infoCode = code; infoText = text }
                        }
                    }
                    DeskProtocol.S_AUDIO_FORMAT -> if (p.size >= 6) {
                        val rate = DeskProtocol.u32(p, 0)
                        audioCodec = p[5].toInt() and 255
                        synchronized(this) {
                            if (codec != DeskProtocol.CODEC_OFF && (audio == null || audio?.rate != rate) && rate in 8000..192000) {
                                audio?.release()
                                audio = DeskAudio(rate)
                                Log.i(TAG, "PC steuern: Ton $rate Hz, ${if (audioCodec == DeskProtocol.CODEC_ADPCM) "ADPCM" else "PCM"}")
                            }
                        }
                        post { soundNote = "" }
                    }
                    DeskProtocol.S_AUDIO -> {
                        val a = synchronized(this) { audio } ?: continue
                        a.push(if (audioCodec == DeskProtocol.CODEC_ADPCM) DeskProtocol.Adpcm.decodeStereo(p) else DeskProtocol.pcm(p))
                        if (!playedLogged && a.playedMs() > 1500) {
                            playedLogged = true
                            Log.i(TAG, "PC steuern: Ton läuft, ${a.playedMs()} ms gespielt")
                        }
                    }
                    DeskProtocol.S_PONG -> {
                        val ms = (SystemClock.elapsedRealtime() - pingSent).toInt()
                        lastPing = ms
                    }
                }
                val now = SystemClock.elapsedRealtime()
                if (now - statTime >= 2000) {
                    val kbit = (bytes * 8 / (now - statTime)).toInt()
                    val fps = frameCount * 1000 / (now - statTime).toInt()
                    bytes = 0
                    frameCount = 0
                    statTime = now
                    val ping = lastPing
                    val via = if (t.viaHub) "Server" else "WLAN"
                    post { status = "$via · $fps B/s · ${if (kbit >= 1000) "%.1f Mbit/s".format(kbit / 1000f) else "$kbit kbit/s"}" + if (ping >= 0) " · $ping ms" else "" }
                }
            }
        }

        @Volatile var lastPing = -1
    }

    class Refused(msg: String) : IOException(msg)

    private fun message(e: Exception): String = when (e) {
        is Refused -> e.message ?: "Abgelehnt."
        is java.net.UnknownHostException -> "Adresse nicht gefunden."
        is java.net.ConnectException -> "Keine Verbindung – läuft am PC DroidLink → „PC freigeben“? Gleiches WLAN? Firewall?"
        is SocketTimeoutException -> "Zeitüberschreitung – der PC antwortet nicht."
        is javax.net.ssl.SSLException -> if (Remote.keyChanged) "Der Server hat einen anderen Schlüssel als beim ersten Mal." else "Verbindung unterbrochen (${e.message})."
        is EOFException -> e.message ?: "Der PC hat die Verbindung beendet."
        else -> e.message ?: e.javaClass.simpleName
    }

    /** "host", "host:port" or "[v6]:port" with the default port of "PC steuern". */
    fun parseAddress(address: String): Pair<String, Int> {
        val a = address.trim()
        val colon = a.lastIndexOf(':')
        if (colon > 0 && (a.indexOf(':') == colon || a.startsWith("[") && colon > a.indexOf(']'))) {
            a.substring(colon + 1).toIntOrNull()?.let { return a.substring(0, colon).trim('[', ']') to it }
        }
        return a.trim('[', ']') to DeskProtocol.PORT
    }

    /** The PC's key is checked against the pairing after the handshake (pinning by fingerprint, see [Session]). */
    @SuppressLint("CustomX509TrustManager", "TrustAllX509TrustManager")
    private object AnyKey : X509TrustManager {
        override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) = Unit
        override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) = Unit
        override fun getAcceptedIssuers(): Array<X509Certificate> = arrayOf()
    }
}

/**
 * The newest picture and a spare one for decoding. The view draws [front] synchronously (software canvas) while
 * holding the lock, so the spare is never drawn while a new picture is decoded into it.
 */
class FrameBuffer {
    private val lock = Object()
    private var front: Bitmap? = null
    private var spare: Bitmap? = null

    fun spare(): Bitmap? = synchronized(lock) { spare.also { spare = null } }

    fun publish(b: Bitmap) = synchronized(lock) {
        val old = front
        front = b
        if (old != null && old !== b && old.isMutable) spare = old
    }

    fun <T> withFront(block: (Bitmap?) -> T): T = synchronized(lock) { block(front) }

    fun clear() = synchronized(lock) {
        front = null
        spare = null
    }
}

/** The PC's sound: a small queue in front of an AudioTrack; old sound is dropped instead of lagging behind. */
class DeskAudio(val rate: Int) {
    private val queue = ArrayBlockingQueue<ShortArray>(400)
    private val queued = AtomicInteger(0)
    @Volatile private var stop = false
    @Volatile private var written = 0L
    private val track: AudioTrack
    private val worker: Thread

    init {
        val min = AudioTrack.getMinBufferSize(rate, AudioFormat.CHANNEL_OUT_STEREO, AudioFormat.ENCODING_PCM_16BIT)
        track = AudioTrack.Builder()
            .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build())
            .setAudioFormat(AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT).setSampleRate(rate).setChannelMask(AudioFormat.CHANNEL_OUT_STEREO).build())
            .setBufferSizeInBytes(maxOf(min * 2, rate * 4 / 8)) // ~125 ms
            .setTransferMode(AudioTrack.MODE_STREAM)
            .setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY)
            .build()
        worker = thread(name = "desk-audio") { loop() }
    }

    fun push(samples: ShortArray) {
        if (samples.isEmpty() || stop) return
        val limit = rate * 3 / 10 // at most ~300 ms waiting
        while (queued.get() > limit) {
            val old = queue.poll() ?: break
            queued.addAndGet(-old.size / 2)
        }
        if (queue.offer(samples)) queued.addAndGet(samples.size / 2)
    }

    fun playedMs(): Long = written * 1000 / rate

    private fun loop() {
        try {
            var playing = false
            while (!stop) {
                if (!playing) {
                    // a little in advance against gaps on the way
                    if (queued.get() < rate * 6 / 100) {
                        Thread.sleep(5)
                        continue
                    }
                    track.play()
                    playing = true
                }
                val s = queue.poll(200, TimeUnit.MILLISECONDS) ?: continue
                queued.addAndGet(-s.size / 2)
                val n = track.write(s, 0, s.size)
                if (n > 0) written += n / 2
            }
        } catch (_: Exception) {
        }
    }

    fun release() {
        stop = true
        worker.join(500)
        runCatching { track.pause(); track.flush() }
        runCatching { track.release() }
    }
}

/** Pairings with PCs (key fingerprint → id, token, name, last address) and the settings of "PC steuern". */
object DeskStore {
    data class Pairing(val fp: String, val deskId: String, val token: String, val name: String, val address: String, val hubId: String, val used: Long)

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("desk", Context.MODE_PRIVATE)

    fun all(ctx: Context): List<Pairing> = prefs(ctx).all.mapNotNull { (k, v) ->
        if (!k.startsWith("pair.") || v !is String) return@mapNotNull null
        val p = v.split('\t')
        if (p.size < 6) null else Pairing(k.removePrefix("pair."), p[0], p[1], p[2], p[3], p[4], p[5].toLongOrNull() ?: 0)
    }.sortedByDescending { it.used }

    fun byFp(ctx: Context, fp: String) = all(ctx).firstOrNull { it.fp == fp }
    fun byDesk(ctx: Context, deskId: String) = all(ctx).firstOrNull { it.deskId == deskId.lowercase() }

    fun save(ctx: Context, p: Pairing) {
        val e = prefs(ctx).edit()
        // one pairing per PC: an old key of the same PC goes
        all(ctx).filter { it.deskId == p.deskId && it.fp != p.fp }.forEach { e.remove("pair.${it.fp}") }
        e.putString("pair.${p.fp}", listOf(p.deskId, p.token, p.name.replace('\t', ' '), p.address, p.hubId, p.used.toString()).joinToString("\t"))
        e.apply()
    }

    fun forget(ctx: Context, fp: String) = prefs(ctx).edit().remove("pair.$fp").apply()

    fun preset(ctx: Context, hub: Boolean) = prefs(ctx).getInt(if (hub) "presetHub" else "presetLan", if (hub) 0 else 1)
    fun setPreset(ctx: Context, hub: Boolean, p: Int) = prefs(ctx).edit().putInt(if (hub) "presetHub" else "presetLan", p).apply()
    fun codec(ctx: Context, hub: Boolean) =
        prefs(ctx).getInt(if (hub) "codecHub" else "codecLan", if (hub) DeskProtocol.CODEC_ADPCM else DeskProtocol.CODEC_PCM)
    fun setCodec(ctx: Context, hub: Boolean, c: Int) = prefs(ctx).edit().putInt(if (hub) "codecHub" else "codecLan", c).apply()
    fun touchpad(ctx: Context) = prefs(ctx).getBoolean("touchpad", false)
    fun setTouchpad(ctx: Context, on: Boolean) = prefs(ctx).edit().putBoolean("touchpad", on).apply()
    fun lockOnExit(ctx: Context) = prefs(ctx).getBoolean("lockOnExit", false)
    fun setLockOnExit(ctx: Context, on: Boolean) = prefs(ctx).edit().putBoolean("lockOnExit", on).apply()
}

/** Finds PCs: in the network (UDP broadcast) and at the remote access server (DESKS). */
object DeskFinder {
    data class Lan(val found: DeskProtocol.Found, val host: String) {
        val address get() = if (found.port == DeskProtocol.PORT) host else "$host:${found.port}"
    }

    fun lan(ctx: Context, timeoutMs: Int = 1500): List<Lan> {
        val result = mutableListOf<Lan>()
        DatagramSocket().use { s ->
            s.broadcast = true
            s.soTimeout = 200
            val msg = "${DeskProtocol.HELLO}?".toByteArray()
            for (a in broadcastAddresses(ctx)) runCatching { s.send(DatagramPacket(msg, msg.size, a, DeskProtocol.DISCOVERY_PORT)) }
            val end = SystemClock.elapsedRealtime() + timeoutMs
            val buf = ByteArray(1024)
            while (SystemClock.elapsedRealtime() < end) {
                val pkt = DatagramPacket(buf, buf.size)
                try {
                    s.receive(pkt)
                } catch (_: SocketTimeoutException) {
                    continue
                }
                val f = DeskProtocol.parseDiscovery(String(pkt.data, 0, pkt.length, Charsets.UTF_8)) ?: continue
                val host = pkt.address.hostAddress ?: continue
                if (result.none { it.found.deskId == f.deskId }) result.add(Lan(f, host))
            }
        }
        return result
    }

    private fun broadcastAddresses(ctx: Context): List<InetAddress> {
        val list = mutableListOf<InetAddress>(InetAddress.getByName("255.255.255.255"))
        val cm = ctx.getSystemService(ConnectivityManager::class.java)
        for (n in cm.allNetworks) {
            val props = cm.getLinkProperties(n) ?: continue
            for (la in props.linkAddresses) {
                val a = la.address as? Inet4Address ?: continue
                if (a.isLoopbackAddress) continue
                val ip = a.address
                val prefix = la.prefixLength
                val mask = if (prefix == 0) 0 else -1 shl (32 - prefix)
                val v = (ip[0].toInt() and 255 shl 24) or (ip[1].toInt() and 255 shl 16) or (ip[2].toInt() and 255 shl 8) or (ip[3].toInt() and 255)
                val b = v or mask.inv()
                list.add(InetAddress.getByAddress(byteArrayOf((b shr 24).toByte(), (b shr 16).toByte(), (b shr 8).toByte(), b.toByte())))
            }
        }
        return list.distinct()
    }

    /** PCs this phone may control through the remote access server (empty without a server). */
    fun hub(ctx: Context): List<DeskProtocol.HubPc> {
        val server = Remote.server(ctx)
        if (server.isBlank()) return emptyList()
        val (h, p) = Remote.parse(server)
        Remote.connect(ctx, h, p, 8000).use { s ->
            Remote.writeLine(s.outputStream, "DESKS 1 ${Remote.id(ctx)} ${Remote.secret(ctx)}")
            val list = mutableListOf<DeskProtocol.HubPc>()
            while (true) {
                val l = Remote.readLine(s.inputStream) ?: break
                if (l == "END") break
                if (l.startsWith("ERR")) throw IOException(l.removePrefix("ERR").trim())
                DeskProtocol.parseHost(l)?.let { list.add(it) }
            }
            return list
        }
    }
}

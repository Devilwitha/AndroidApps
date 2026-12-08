package com.bollshii.droidlink

import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.graphics.Point
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import android.view.Display
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * DroidLink's own transmission: captures the screen (MediaProjection), sends it as JPEG frames to the PC
 * (DroidLink.exe) and carries out the input coming back ([Control]). Foreground service while it runs.
 */
class StreamService : Service() {
    companion object {
        private const val TAG = "DroidLink"
        private const val CHANNEL = "stream"
        private const val NOTIFICATION_ID = 3
        const val EXTRA_RESULT_CODE = "code"
        const val EXTRA_DATA = "data"
        private const val ACTION_STOP = "com.bollshii.droidlink.STOP"

        var running by mutableStateOf(false)
            private set
        var pin by mutableStateOf("")
            private set
        var clients by mutableStateOf<List<String>>(emptyList())
            private set
        var status by mutableStateOf("")
            private set
        /** Frames sent since the start (for the UI and the CI test). */
        var framesSent by mutableStateOf(0L)
            private set
        /** How the last transmission ended, if worth saying (e.g. stopped from the PC). */
        var ended by mutableStateOf("")
            private set

        fun start(ctx: Context, resultCode: Int, data: Intent) {
            ContextCompat.startForegroundService(
                ctx, Intent(ctx, StreamService::class.java).putExtra(EXTRA_RESULT_CODE, resultCode).putExtra(EXTRA_DATA, data)
            )
        }

        fun stop(ctx: Context) {
            ctx.stopService(Intent(ctx, StreamService::class.java))
        }

        fun deviceName(ctx: Context): String =
            Settings.Global.getString(ctx.contentResolver, Settings.Global.DEVICE_NAME)?.takeIf { it.isNotBlank() } ?: Build.MODEL
    }

    private class Client(val socket: Socket, val out: DataOutputStream, val name: String) {
        @Volatile var lastSent = 0L
    }

    private lateinit var control: Control
    private var projection: MediaProjection? = null
    private var display: VirtualDisplay? = null
    private var reader: ImageReader? = null
    private val worker = HandlerThread("droidlink-capture").apply { start() }
    private val handler = Handler(worker.looper)
    private var server: ServerSocket? = null
    private var discovery: DatagramSocket? = null
    private var multicastLock: WifiManager.MulticastLock? = null
    private val connected = CopyOnWriteArrayList<Client>()
    @Volatile private var endNote = ""

    // Settings the PC can change (C_CONFIG).
    @Volatile private var maxEdge = 1280
    @Volatile private var quality = 70
    @Volatile private var fps = 30

    private var frameW = 0
    private var frameH = 0
    private var lastFrame = 0L
    @Volatile private var latest: ByteArray? = null
    private val frameLock = Object()
    private var frameSeq = 0L
    private var bitmap: Bitmap? = null
    private val jpeg = ByteArrayOutputStream(256 * 1024)

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (projection != null) return START_NOT_STICKY
        ended = ""
        val code = intent?.getIntExtra(EXTRA_RESULT_CODE, Activity.RESULT_CANCELED) ?: Activity.RESULT_CANCELED
        @Suppress("DEPRECATION")
        val data = intent?.getParcelableExtra<Intent>(EXTRA_DATA)
        getSystemService(NotificationManager::class.java)
            .createNotificationChannel(NotificationChannel(CHANNEL, "Bildschirmübertragung", NotificationManager.IMPORTANCE_LOW))
        // Android 14: the foreground service must run before the projection is created.
        ServiceCompat.startForeground(this, NOTIFICATION_ID, notification("Startet …"), ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
        if (code != Activity.RESULT_OK || data == null) {
            status = "Bildschirmaufnahme nicht erlaubt."
            stopSelf()
            return START_NOT_STICKY
        }
        control = Control(this)
        ShizukuInput.bind()
        try {
            val p = getSystemService(MediaProjectionManager::class.java).getMediaProjection(code, data)
            projection = p
            p.registerCallback(object : MediaProjection.Callback() {
                override fun onStop() {
                    Log.i(TAG, "Aufnahme vom System beendet")
                    stopSelf()
                }
            }, handler)
            createDisplay(p)
            getSystemService(DisplayManager::class.java).registerDisplayListener(displayListener, handler)
        } catch (e: Exception) {
            Log.e(TAG, "Aufnahme fehlgeschlagen", e)
            status = "Aufnahme fehlgeschlagen: ${e.message}"
            stopSelf()
            return START_NOT_STICKY
        }
        pin = (1000..9999).random().toString()
        running = true
        framesSent = 0
        try {
            startServer()
        } catch (e: Exception) {
            status = "Port ${Protocol.PORT} belegt: ${e.message}"
            stopSelf()
            return START_NOT_STICKY
        }
        startDiscovery()
        updateStatus()
        return START_NOT_STICKY
    }

    // ---------------------------------------------------------------- capture

    private fun realSize(): Point = Point().also {
        @Suppress("DEPRECATION")
        getSystemService(DisplayManager::class.java).getDisplay(Display.DEFAULT_DISPLAY).getRealSize(it)
    }

    /** Picture size: the display scaled to [maxEdge] (even numbers for the encoder). */
    private fun targetSize(): Point {
        val real = realSize()
        val edge = max(real.x, real.y)
        val f = if (maxEdge in 1 until edge) maxEdge.toFloat() / edge else 1f
        return Point(((real.x * f).roundToInt() / 2) * 2, ((real.y * f).roundToInt() / 2) * 2)
    }

    private fun createDisplay(p: MediaProjection) {
        val size = targetSize()
        frameW = size.x
        frameH = size.y
        val r = ImageReader.newInstance(frameW, frameH, PixelFormat.RGBA_8888, 2)
        r.setOnImageAvailableListener({ onImage(it) }, handler)
        reader = r
        display = p.createVirtualDisplay(
            "DroidLink", frameW, frameH, resources.displayMetrics.densityDpi,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, r.surface, null, handler,
        )
        Log.i(TAG, "Aufnahme ${frameW}x$frameH")
    }

    /** Rotation or changed size: same projection, new picture size (Android 14 allows only one virtual display). */
    private fun resizeDisplay() {
        val d = display ?: return
        val size = targetSize()
        if (size.x == frameW && size.y == frameH) return
        val old = reader
        frameW = size.x
        frameH = size.y
        val r = ImageReader.newInstance(frameW, frameH, PixelFormat.RGBA_8888, 2)
        r.setOnImageAvailableListener({ onImage(it) }, handler)
        reader = r
        d.resize(frameW, frameH, resources.displayMetrics.densityDpi)
        d.surface = r.surface
        old?.close()
        bitmap = null
        Log.i(TAG, "Neue Größe ${frameW}x$frameH")
    }

    private val displayListener = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(displayId: Int) {}
        override fun onDisplayRemoved(displayId: Int) {}
        override fun onDisplayChanged(displayId: Int) {
            if (displayId == Display.DEFAULT_DISPLAY) resizeDisplay()
        }
    }

    private fun onImage(r: ImageReader) {
        val image = try { r.acquireLatestImage() } catch (_: Exception) { null } ?: return
        try {
            val now = SystemClock.uptimeMillis()
            if (connected.isEmpty() || now - lastFrame < 1000L / fps.coerceIn(1, 60)) return
            lastFrame = now
            val plane = image.planes[0]
            val rowPixels = plane.rowStride / plane.pixelStride
            val w = image.width
            val h = image.height
            var bmp = bitmap
            if (bmp == null || bmp.width != rowPixels || bmp.height != h) {
                bmp = Bitmap.createBitmap(rowPixels, h, Bitmap.Config.ARGB_8888)
                bitmap = bmp
            }
            bmp.copyPixelsFromBuffer(plane.buffer.rewind())
            val frame = if (rowPixels == w) bmp else Bitmap.createBitmap(bmp, 0, 0, w, h)
            jpeg.reset()
            frame.compress(Bitmap.CompressFormat.JPEG, quality.coerceIn(20, 95), jpeg)
            if (frame !== bmp) frame.recycle()
            synchronized(frameLock) {
                latest = jpeg.toByteArray()
                frameSeq++
                frameLock.notifyAll()
            }
        } catch (e: Exception) {
            Log.w(TAG, "Bild", e)
        } finally {
            image.close()
        }
    }

    // ---------------------------------------------------------------- network

    private fun startServer() {
        val s = ServerSocket(Protocol.PORT)
        server = s
        thread(name = "droidlink-server", isDaemon = true) {
            while (!s.isClosed) {
                val socket = try { s.accept() } catch (_: SocketException) { break }
                thread(name = "droidlink-client", isDaemon = true) { serve(socket) }
            }
        }
    }

    private fun serve(socket: Socket) {
        val peer = socket.inetAddress
        val local = peer.isLoopbackAddress // adb forward (USB): the PC is already trusted by adb
        var client: Client? = null
        try {
            socket.tcpNoDelay = true
            socket.soTimeout = 15_000
            val input = DataInputStream(BufferedInputStream(socket.getInputStream()))
            val out = DataOutputStream(BufferedOutputStream(socket.getOutputStream(), 256 * 1024))
            val hello = readLine(input)?.split(' ') ?: return
            if (hello.size < 2 || hello[0] != Protocol.HELLO) return
            if (!local && hello.getOrNull(2) != pin) {
                out.write("ERR Falscher PIN\n".toByteArray())
                out.flush()
                Log.i(TAG, "Falscher PIN von ${peer.hostAddress}")
                return
            }
            out.write("OK $frameW $frameH ${deviceName(this).replace(' ', '_')}\n".toByteArray())
            out.flush()
            socket.soTimeout = 0
            val c = Client(socket, out, if (local) "USB (adb)" else peer.hostAddress ?: "?")
            client = c
            connected += c
            onClientsChanged()
            Log.i(TAG, "Verbunden: ${c.name}")
            thread(name = "droidlink-send", isDaemon = true) { sendLoop(c) }
            readControl(input)
        } catch (_: Exception) {
        } finally {
            client?.let { connected -= it; onClientsChanged(); Log.i(TAG, "Getrennt: ${it.name}") }
            try { socket.close() } catch (_: Exception) {}
        }
    }

    private fun sendLoop(c: Client) {
        var seen = 0L
        try {
            while (!c.socket.isClosed) {
                var next: ByteArray? = null
                synchronized(frameLock) {
                    while (frameSeq == seen && !c.socket.isClosed && running) frameLock.wait(500)
                    seen = frameSeq
                    next = latest
                }
                if (!running) break
                // Only the newest picture is sent: a slow connection skips frames instead of lagging behind.
                val data = next ?: continue
                c.out.writeByte(Protocol.MSG_FRAME)
                c.out.writeInt(data.size)
                c.out.write(data)
                c.out.flush()
                framesSent++
            }
        } catch (_: Exception) {
            try { c.socket.close() } catch (_: Exception) {}
        }
    }

    private fun readControl(input: DataInputStream) {
        while (true) {
            when (input.readUnsignedByte()) {
                Protocol.C_TOUCH -> {
                    val action = input.readUnsignedByte()
                    val x = input.readUnsignedShort() / 65535f
                    val y = input.readUnsignedShort() / 65535f
                    control.touch(action, x, y)
                }
                Protocol.C_KEY -> {
                    val action = input.readUnsignedByte()
                    val code = input.readUnsignedShort()
                    val meta = input.readUnsignedShort()
                    control.key(action, code, meta)
                }
                Protocol.C_TEXT -> {
                    val bytes = ByteArray(input.readUnsignedShort())
                    input.readFully(bytes)
                    control.text(String(bytes, Charsets.UTF_8))
                }
                Protocol.C_SCROLL -> {
                    val x = input.readUnsignedShort() / 65535f
                    val y = input.readUnsignedShort() / 65535f
                    val h = input.readShort() / 100f
                    val v = input.readShort() / 100f
                    control.scroll(x, y, h, v)
                }
                Protocol.C_GAMEPAD -> {
                    val buttons = input.readInt()
                    val lx = input.readUnsignedShort()
                    val ly = input.readUnsignedShort()
                    val rx = input.readUnsignedShort()
                    val ry = input.readUnsignedShort()
                    val lt = input.readUnsignedShort()
                    val rt = input.readUnsignedShort()
                    val hat = input.readUnsignedByte()
                    control.gamepad(buttons, lx, ly, rx, ry, lt, rt, hat)
                }
                Protocol.C_ACTION -> control.global(input.readUnsignedByte())
                Protocol.C_CONFIG -> {
                    val edge = input.readUnsignedShort()
                    val q = input.readUnsignedByte()
                    val f = input.readUnsignedByte()
                    maxEdge = if (edge == 0) 10_000 else edge.coerceIn(320, 4096)
                    quality = q.coerceIn(20, 95)
                    fps = f.coerceIn(5, 60)
                    handler.post { resizeDisplay() }
                }
                Protocol.C_PING -> {}
                Protocol.C_STOP -> {
                    Log.i(TAG, "Übertragung vom PC aus gestoppt")
                    endNote = "Übertragung vom PC aus gestoppt."
                    Handler(mainLooper).post { stopSelf() }
                    return
                }
                else -> return // unknown message: protocol out of step
            }
        }
    }

    private fun readLine(input: DataInputStream): String? {
        val sb = StringBuilder()
        while (sb.length < 200) {
            val b = input.read()
            if (b < 0) return null
            if (b == '\n'.code) return sb.toString().trim()
            sb.append(b.toChar())
        }
        return null
    }

    /** Answers the PC's search ("DROIDLINK?") in the local network. */
    private fun startDiscovery() {
        try {
            multicastLock = getSystemService(WifiManager::class.java).createMulticastLock("droidlink").apply {
                setReferenceCounted(false)
                acquire()
            }
        } catch (_: Exception) {
        }
        val sock = try {
            DatagramSocket(null).apply { reuseAddress = true; broadcast = true; bind(java.net.InetSocketAddress(Protocol.DISCOVERY_PORT)) }
        } catch (e: Exception) {
            Log.w(TAG, "Suche im WLAN nicht möglich", e)
            return
        }
        discovery = sock
        thread(name = "droidlink-discovery", isDaemon = true) {
            val buf = ByteArray(256)
            while (!sock.isClosed) {
                try {
                    val packet = DatagramPacket(buf, buf.size)
                    sock.receive(packet)
                    val msg = String(packet.data, 0, packet.length)
                    if (!msg.startsWith("DROIDLINK?")) continue
                    val answer = "DROIDLINK|${deviceName(this)}|${Protocol.PORT}|1".toByteArray()
                    sock.send(DatagramPacket(answer, answer.size, packet.address, packet.port))
                } catch (_: Exception) {
                    if (sock.isClosed) break
                }
            }
        }
    }

    private fun onClientsChanged() {
        clients = connected.map { it.name }
        updateStatus()
    }

    private fun updateStatus() {
        // A client thread may end after onDestroy: neither bring back the status nor the notification then.
        if (!running) return
        val text = if (connected.isEmpty()) "Bereit – PIN $pin" else "Verbunden mit ${connected.joinToString { it.name }}"
        status = text
        try {
            getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, notification(text))
        } catch (_: Exception) {
        }
    }

    private fun notification(text: String): Notification {
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), PendingIntent.FLAG_IMMUTABLE,
        )
        val stop = PendingIntent.getService(
            this, 1, Intent(this, StreamService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE,
        )
        return NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle("DroidLink überträgt den Bildschirm")
            .setContentText(text)
            .setContentIntent(open)
            .addAction(0, "Übertragung stoppen", stop)
            .setOngoing(true)
            .setSilent(true)
            .build()
    }

    override fun onDestroy() {
        running = false
        clients = emptyList()
        status = ""
        ended = endNote
        try { getSystemService(DisplayManager::class.java).unregisterDisplayListener(displayListener) } catch (_: Exception) {}
        try { server?.close() } catch (_: Exception) {}
        try { discovery?.close() } catch (_: Exception) {}
        connected.forEach { try { it.socket.close() } catch (_: Exception) {} }
        connected.clear()
        try { multicastLock?.release() } catch (_: Exception) {}
        display?.release()
        reader?.close()
        projection?.stop()
        projection = null
        synchronized(frameLock) { frameLock.notifyAll() }
        worker.quitSafely()
        super.onDestroy()
    }
}

package com.bollshii.droidlink

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.PointF
import android.os.Handler
import android.os.HandlerThread
import android.text.InputType
import android.view.HapticFeedbackConstants
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.ViewConfiguration
import android.view.inputmethod.BaseInputConnection
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Shows the PC's screen and turns touches into mouse input. Two modes:
 *  - Touch: tap = click there, drag = drag with the left button, hold = right click, two fingers = scroll.
 *  - Touchpad: one finger moves the pointer, tap = click, hold + move = drag, two-finger tap = right click.
 * In both: pinch zooms the picture; while zoomed, two fingers move it. The soft keyboard types on the PC.
 * Drawn on its own thread into the surface (software canvas, synchronous: see [FrameBuffer]).
 */
@SuppressLint("ViewConstructor")
class DeskView(ctx: Context) : SurfaceView(ctx), SurfaceHolder.Callback {
    var touchpad = DeskStore.touchpad(ctx)
    /** Called on every new touch (the viewer hides its menu). */
    var onTouchStart: (() -> Unit)? = null

    private val renderThread = HandlerThread("desk-render").apply { start() }
    private val render = Handler(renderThread.looper)
    private val drawLock = Any()
    @Volatile private var surfaceReady = false
    private val pending = AtomicBoolean(false)
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val matrix = Matrix()

    // picture transform: written on the UI thread, read on the render thread
    private val tLock = Any()
    private var zoom = 1f
    private var panX = 0f
    private var panY = 0f
    @Volatile private var imgW = 0
    @Volatile private var imgH = 0

    private val density = resources.displayMetrics.density
    private val slop = ViewConfiguration.get(ctx).scaledTouchSlop.toFloat()

    init {
        holder.addCallback(this)
        isFocusable = true
        isFocusableInTouchMode = true
    }

    // ------------------------------------------------------------ drawing

    override fun surfaceCreated(h: SurfaceHolder) {
        synchronized(drawLock) { surfaceReady = true }
        requestRender()
    }

    override fun surfaceChanged(h: SurfaceHolder, format: Int, width: Int, height: Int) = requestRender()

    override fun surfaceDestroyed(h: SurfaceHolder) {
        synchronized(drawLock) { surfaceReady = false }
    }

    fun release() {
        renderThread.quitSafely()
    }

    /** A new picture (from the network thread). */
    fun onFrame() = requestRender()

    /** The PC's pointer moved: in touchpad mode the zoomed picture follows it. */
    fun onCursor() {
        if (touchpad && zoom > 1.01f) post { followCursor(); requestRender() }
    }

    fun requestRender() {
        if (!pending.getAndSet(true)) render.post {
            pending.set(false)
            draw()
        }
    }

    private fun draw() {
        synchronized(drawLock) {
            if (!surfaceReady) return
            val c = try {
                holder.lockCanvas()
            } catch (_: Exception) {
                null
            } ?: return
            try {
                c.drawColor(Color.BLACK)
                Desk.frames.withFront { b ->
                    if (b != null && !b.isRecycled) {
                        imgW = b.width
                        imgH = b.height
                        val g = geometry(b.width.toFloat(), b.height.toFloat(), c.width.toFloat(), c.height.toFloat())
                        matrix.setScale(g[0], g[0])
                        matrix.postTranslate(g[1], g[2])
                        c.drawBitmap(b, matrix, paint)
                    }
                }
            } finally {
                runCatching { holder.unlockCanvasAndPost(c) }
            }
        }
    }

    /** Scale and offset of the picture in the view [vw]×[vh] (fit, then zoom and pan, kept on screen). */
    private fun geometry(bw: Float, bh: Float, vw: Float, vh: Float): FloatArray = synchronized(tLock) {
        val s = min(vw / bw, vh / bh) * zoom
        val w = bw * s
        val h = bh * s
        var tx = (vw - w) / 2 + panX
        var ty = (vh - h) / 2 + panY
        tx = if (w > vw) tx.coerceIn(vw - w, 0f) else (vw - w) / 2
        ty = if (h > vh) ty.coerceIn(vh - h, 0f) else (vh - h) / 2
        panX = tx - (vw - w) / 2
        panY = ty - (vh - h) / 2
        floatArrayOf(s, tx, ty)
    }

    private fun geometry(): FloatArray? {
        val bw = imgW
        val bh = imgH
        if (bw == 0 || width == 0) return null
        return geometry(bw.toFloat(), bh.toFloat(), width.toFloat(), height.toFloat())
    }

    /** View point → 0..1 across the PC's screen. */
    private fun toImage(x: Float, y: Float): PointF? {
        val g = geometry() ?: return null
        return PointF(((x - g[1]) / (imgW * g[0])).coerceIn(0f, 1f), ((y - g[2]) / (imgH * g[0])).coerceIn(0f, 1f))
    }

    fun resetZoom() {
        synchronized(tLock) {
            zoom = 1f
            panX = 0f
            panY = 0f
        }
        requestRender()
    }

    private fun followCursor() {
        val g = geometry() ?: return
        val cx = g[1] + Desk.cursorX * imgW * g[0]
        val cy = g[2] + Desk.cursorY * imgH * g[0]
        val m = 60 * density
        synchronized(tLock) {
            if (cx < m) panX += m - cx else if (cx > width - m) panX -= cx - (width - m)
            if (cy < m) panY += m - cy else if (cy > height - m) panY -= cy - (height - m)
        }
    }

    // ------------------------------------------------------------ touch

    private enum class G { NONE, PENDING, DRAG, MOVE, LONG, MOUSE_DRAG, TWO, PINCH, PAN, SCROLL, DONE }

    private var g = G.NONE
    private var downX = 0f
    private var downY = 0f
    private var lastX = 0f
    private var lastY = 0f
    private var span0 = 0f
    private var cx0 = 0f
    private var cy0 = 0f
    private var lastCx = 0f
    private var lastCy = 0f
    private var zoom0 = 1f
    private var tx0 = 0f
    private var ty0 = 0f
    private var s0 = 1f
    private var twoStart = 0L
    private var twoMoved = false
    private var scrollX = 0f
    private var scrollY = 0f
    private var relX = 0f
    private var relY = 0f
    private var lastTapTime = 0L
    private var lastTapX = 0f
    private var lastTapY = 0f
    private val longPress = Runnable { onLongPress() }

    private fun send(m: ByteArray) = Desk.send(m)
    private fun moveTo(x: Float, y: Float) = toImage(x, y)?.let { send(DeskProtocol.move(it.x, it.y)) }

    private fun click(button: Int) {
        send(DeskProtocol.button(button, true))
        send(DeskProtocol.button(button, false))
    }

    private fun span(e: MotionEvent) = hypot(e.getX(0) - e.getX(1), e.getY(0) - e.getY(1))
    private fun midX(e: MotionEvent) = (e.getX(0) + e.getX(1)) / 2
    private fun midY(e: MotionEvent) = (e.getY(0) + e.getY(1)) / 2

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                requestFocus()
                onTouchStart?.invoke()
                g = G.PENDING
                downX = e.x
                downY = e.y
                lastX = e.x
                lastY = e.y
                postDelayed(longPress, 450)
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                removeCallbacks(longPress)
                if (e.pointerCount == 2 && g in listOf(G.PENDING, G.MOVE, G.DRAG, G.MOUSE_DRAG, G.LONG)) {
                    if (g == G.DRAG || g == G.MOUSE_DRAG) send(DeskProtocol.button(DeskProtocol.BUTTON_LEFT, false))
                    g = G.TWO
                    span0 = span(e).coerceAtLeast(1f)
                    cx0 = midX(e)
                    cy0 = midY(e)
                    lastCx = cx0
                    lastCy = cy0
                    twoStart = e.eventTime
                    twoMoved = false
                    scrollX = 0f
                    scrollY = 0f
                    val geo = geometry()
                    zoom0 = synchronized(tLock) { zoom }
                    s0 = geo?.get(0) ?: 1f
                    tx0 = geo?.get(1) ?: 0f
                    ty0 = geo?.get(2) ?: 0f
                } else if (e.pointerCount > 2) g = G.DONE
            }
            MotionEvent.ACTION_MOVE -> when (g) {
                G.PENDING -> if (hypot(e.x - downX, e.y - downY) > slop) {
                    removeCallbacks(longPress)
                    if (touchpad) {
                        g = G.MOVE
                        relative(e.x - downX, e.y - downY)
                    } else {
                        moveTo(downX, downY)
                        send(DeskProtocol.button(DeskProtocol.BUTTON_LEFT, true))
                        g = G.DRAG
                        moveTo(e.x, e.y)
                    }
                    lastX = e.x
                    lastY = e.y
                }
                G.DRAG -> moveTo(e.x, e.y)
                G.MOVE, G.MOUSE_DRAG -> {
                    relative(e.x - lastX, e.y - lastY)
                    lastX = e.x
                    lastY = e.y
                }
                G.TWO, G.PINCH, G.PAN, G.SCROLL -> if (e.pointerCount >= 2) two(e)
                else -> Unit
            }
            MotionEvent.ACTION_POINTER_UP -> {
                if (g == G.TWO && !twoMoved && e.eventTime - twoStart < 350) {
                    performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
                    if (!touchpad) moveTo(cx0, cy0)
                    click(DeskProtocol.BUTTON_RIGHT)
                }
                if (g in listOf(G.TWO, G.PINCH, G.PAN, G.SCROLL)) g = G.DONE
            }
            MotionEvent.ACTION_UP -> {
                removeCallbacks(longPress)
                when (g) {
                    G.PENDING -> tap(e.x, e.y, e.eventTime)
                    G.DRAG, G.MOUSE_DRAG -> send(DeskProtocol.button(DeskProtocol.BUTTON_LEFT, false))
                    else -> Unit
                }
                g = G.NONE
            }
            MotionEvent.ACTION_CANCEL -> {
                removeCallbacks(longPress)
                if (g == G.DRAG || g == G.MOUSE_DRAG) send(DeskProtocol.button(DeskProtocol.BUTTON_LEFT, false))
                g = G.NONE
            }
        }
        return true
    }

    private fun tap(x0: Float, y0: Float, time: Long) {
        var x = x0
        var y = y0
        // A quick second tap lands exactly on the first one, so Windows sees a double click.
        if (time - lastTapTime < 450 && hypot(x - lastTapX, y - lastTapY) < 40 * density) {
            x = lastTapX
            y = lastTapY
        }
        lastTapTime = time
        lastTapX = x
        lastTapY = y
        if (!touchpad) moveTo(x, y)
        click(DeskProtocol.BUTTON_LEFT)
    }

    private fun onLongPress() {
        if (g != G.PENDING) return
        performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
        if (touchpad) {
            send(DeskProtocol.button(DeskProtocol.BUTTON_LEFT, true))
            g = G.MOUSE_DRAG
        } else {
            moveTo(downX, downY)
            click(DeskProtocol.BUTTON_RIGHT)
            g = G.LONG
        }
    }

    /** Touchpad: finger movement → pointer movement in PC pixels (1:1 with the picture, a little faster when quick). */
    private fun relative(dx: Float, dy: Float) {
        val geo = geometry() ?: return
        val sw = Desk.screenW.takeIf { it > 0 } ?: imgW
        val k = sw / (imgW * geo[0]) * 1.3f * (1f + min(1f, hypot(dx, dy) / (24 * density)))
        relX += dx * k
        relY += dy * k
        val ix = relX.toInt()
        val iy = relY.toInt()
        if (ix != 0 || iy != 0) {
            send(DeskProtocol.rel(ix.coerceIn(-32000, 32000), iy.coerceIn(-32000, 32000)))
            relX -= ix
            relY -= iy
        }
    }

    private fun two(e: MotionEvent) {
        val sp = span(e)
        val cx = midX(e)
        val cy = midY(e)
        if (g == G.TWO) {
            when {
                abs(sp - span0) > slop * 2 -> g = G.PINCH
                hypot(cx - cx0, cy - cy0) > slop -> g = if (synchronized(tLock) { zoom } > 1.01f) G.PAN else G.SCROLL
                else -> return
            }
            twoMoved = true
            lastCx = cx
            lastCy = cy
        }
        when (g) {
            G.PINCH -> {
                val z = (zoom0 * sp / span0).coerceIn(1f, 6f)
                // the point under the fingers stays under them
                val ix = (cx0 - tx0) / s0
                val iy = (cy0 - ty0) / s0
                val s1 = s0 / zoom0 * z
                synchronized(tLock) {
                    zoom = z
                    panX = cx - ix * s1 - (width - imgW * s1) / 2
                    panY = cy - iy * s1 - (height - imgH * s1) / 2
                }
                requestRender()
            }
            G.PAN -> {
                synchronized(tLock) {
                    panX += cx - lastCx
                    panY += cy - lastCy
                }
                lastCx = cx
                lastCy = cy
                requestRender()
            }
            G.SCROLL -> {
                // like on a touch screen: fingers down = content down = wheel up; one notch per 40 dp
                scrollY += cy - lastCy
                scrollX += cx - lastCx
                lastCx = cx
                lastCy = cy
                val unit = 40 * density
                val v = (scrollY * 120 / unit).roundToInt()
                val h = (-scrollX * 120 / unit).roundToInt()
                if (abs(v) >= 15 || abs(h) >= 15) {
                    send(DeskProtocol.wheel(v, h))
                    scrollY -= v * unit / 120
                    scrollX += h * unit / 120
                }
            }
            else -> Unit
        }
    }

    // ------------------------------------------------------------ keyboard

    override fun onCheckIsTextEditor() = true

    override fun onCreateInputConnection(out: EditorInfo): InputConnection {
        // no suggestions and no composing: every character goes to the PC at once
        out.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        out.imeOptions = EditorInfo.IME_FLAG_NO_EXTRACT_UI or EditorInfo.IME_FLAG_NO_FULLSCREEN or EditorInfo.IME_ACTION_NONE
        return object : BaseInputConnection(this, false) {
            private var composing = ""

            /** Replaces what the keyboard is still composing on the PC (Backspace + the new text). */
            private fun replaceComposing(text: String) {
                var same = 0
                while (same < composing.length && same < text.length && composing[same] == text[same]) same++
                repeat(composing.length - same) { DeskKeys.press(DeskProtocol.VK_BACK) }
                if (text.length > same) DeskKeys.typed(text.substring(same))
                composing = text
            }

            override fun commitText(text: CharSequence, newCursorPosition: Int): Boolean {
                replaceComposing(text.toString())
                composing = ""
                return true
            }

            override fun setComposingText(text: CharSequence, newCursorPosition: Int): Boolean {
                replaceComposing(text.toString())
                return true
            }

            override fun finishComposingText(): Boolean {
                composing = ""
                return true
            }

            override fun deleteSurroundingText(beforeLength: Int, afterLength: Int): Boolean {
                repeat(beforeLength.coerceAtMost(50)) { DeskKeys.press(DeskProtocol.VK_BACK) }
                repeat(afterLength.coerceAtMost(50)) { DeskKeys.press(DeskProtocol.VK_DELETE) }
                return true
            }

            override fun sendKeyEvent(event: KeyEvent): Boolean {
                hardwareKey(event, event.action == KeyEvent.ACTION_DOWN)
                return true
            }

            override fun performEditorAction(actionCode: Int): Boolean {
                DeskKeys.press(DeskProtocol.VK_RETURN)
                return true
            }
        }
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean = hardwareKey(event, true) || super.onKeyDown(keyCode, event)
    override fun onKeyUp(keyCode: Int, event: KeyEvent): Boolean = hardwareKey(event, false) || super.onKeyUp(keyCode, event)

    /** Keys of an attached keyboard (and some of the soft keyboard): characters as text, the rest as Windows keys. */
    private fun hardwareKey(e: KeyEvent, down: Boolean): Boolean {
        when (e.keyCode) {
            KeyEvent.KEYCODE_BACK, KeyEvent.KEYCODE_VOLUME_UP, KeyEvent.KEYCODE_VOLUME_DOWN, KeyEvent.KEYCODE_VOLUME_MUTE,
            KeyEvent.KEYCODE_POWER, KeyEvent.KEYCODE_HOME, KeyEvent.KEYCODE_APP_SWITCH -> return false
        }
        val modifiers = e.isCtrlPressed || e.isAltPressed || e.isMetaPressed
        val ch = e.getUnicodeChar(e.metaState)
        if (!modifiers && ch != 0 && !Character.isISOControl(ch)) {
            if (down) DeskKeys.typed(String(Character.toChars(ch)))
            return true
        }
        val vk = DeskProtocol.vk(e.keyCode)
        if (vk == 0) return false
        DeskKeys.raw(vk, down) // held keys repeat on the PC like on a real keyboard
        return true
    }
}

/** Typing on the PC, with Ctrl/Alt/Shift/Win from the viewer's key row (held for the next key). */
object DeskKeys {
    var ctrl by mutableStateOf(false)
    var alt by mutableStateOf(false)
    var shift by mutableStateOf(false)
    var win by mutableStateOf(false)

    private val anyHeld get() = ctrl || alt || shift || win

    private fun held(): List<Int> = buildList {
        if (ctrl) add(DeskProtocol.VK_LCONTROL)
        if (alt) add(DeskProtocol.VK_LMENU)
        if (shift) add(DeskProtocol.VK_LSHIFT)
        if (win) add(DeskProtocol.VK_LWIN)
    }

    private fun release() {
        ctrl = false
        alt = false
        shift = false
        win = false
    }

    fun raw(vk: Int, down: Boolean) = Desk.send(DeskProtocol.key(vk, down))

    /** A key from the key row or the keyboard: with the held modifiers, if any. */
    fun press(vk: Int) {
        val mods = held()
        mods.forEach { raw(it, true) }
        raw(vk, true)
        raw(vk, false)
        mods.asReversed().forEach { raw(it, false) }
        if (mods.isNotEmpty()) main { release() }
    }

    /** Text from the keyboard; with a held modifier a single letter becomes a shortcut (Ctrl+C …). */
    fun typed(s: String) {
        if (s.isEmpty()) return
        if (anyHeld && s.length == 1 && DeskProtocol.vkForChar(s[0]) != 0) {
            press(DeskProtocol.vkForChar(s[0]))
            return
        }
        Desk.send(DeskProtocol.text(s))
        if (anyHeld) main { release() }
    }

    /** Win tapped twice: the Start menu. */
    fun toggleWin() {
        if (win && !ctrl && !alt && !shift) {
            win = false
            raw(DeskProtocol.VK_LWIN, true)
            raw(DeskProtocol.VK_LWIN, false)
        } else win = !win
    }

    private val handler by lazy { Handler(android.os.Looper.getMainLooper()) }
    private fun main(block: () -> Unit) = handler.post(block)
}

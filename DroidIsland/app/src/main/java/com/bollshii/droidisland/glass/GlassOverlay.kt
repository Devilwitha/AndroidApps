package com.bollshii.droidisland.glass

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.RenderNode
import android.graphics.RuntimeShader
import android.graphics.Shader
import android.provider.Settings
import android.view.View
import android.view.WindowManager
import android.view.animation.LinearInterpolator
import androidx.annotation.RequiresApi
import androidx.core.animation.doOnEnd
import kotlin.math.PI
import kotlin.math.max

/**
 * Fold transition in the style of Duo Fold Live ("windowed glass"): a screenshot of the screen is projected
 * through the hinge geometry, blurred and darkened towards the moving edge (shader: [DuoGlassShader]).
 *
 * - [Mode.COVER]: cover screen while opening; its content folds away with the hinge.
 * - [Mode.INNER_OPEN]: inner screen while opening; right half = clean cover preview, left half = its frosted
 *   reflection, swinging open with the hinge; dissolves shortly before fully open.
 * - [Mode.INNER_CLOSE]: inner screen while closing; the left half folds in, the right half stays live.
 * - [Mode.BLACK]: only the black handoff fade (Samsung's panel switch).
 * The angle is the hinge angle in degrees (0 = closed, 180 = flat).
 */
@RequiresApi(33)
class GlassOverlay(private val ctx: Context, private val wm: WindowManager) {
    enum class Mode { COVER, INNER_OPEN, INNER_CLOSE, BLACK }

    private var view: GlassView? = null
    private var anim: ValueAnimator? = null

    val showing: Boolean get() = view != null

    /** Shows (or switches) the effect. [content] = screenshot of the outgoing screen. */
    fun show(mode: Mode, content: Bitmap?, angle: Float) {
        anim?.cancel()
        val v = view ?: add() ?: return
        v.mode = mode
        v.content = content
        v.angle = angle
        v.black = 0f
        v.fade = 1f
        v.invalidate()
    }

    fun angle(a: Float) {
        view?.let {
            it.angle = a
            it.invalidate()
        }
    }

    /** Panel switch: start fully black, then fade the black away over [ms] (Duo: 300 ms) into [mode]. */
    fun handoff(mode: Mode, content: Bitmap?, angle: Float, ms: Long = 300) {
        show(mode, content, angle)
        val v = view ?: return
        v.black = 1f
        animate(ms, { v.black = 1f - it }) {}
    }

    /** Closing finished on the other panel: black that fades away, then gone. */
    fun blackOut(ms: Long = 300) {
        show(Mode.BLACK, null, 0f)
        val v = view ?: return
        v.black = 1f
        animate(ms, { v.black = 1f - it }) { stop() }
    }

    fun fadeOut(ms: Long = 250) {
        val v = view ?: return
        val from = v.fade
        animate(ms, { v.fade = from * (1f - it) }) { stop() }
    }

    fun stop() {
        anim?.let {
            anim = null
            it.cancel()
        }
        view?.let {
            try {
                wm.removeView(it)
            } catch (_: Exception) {
            }
        }
        view = null
    }

    private fun animate(ms: Long, step: (Float) -> Unit, end: () -> Unit) {
        anim?.cancel()
        val v = view ?: return
        val a = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = ms
            interpolator = LinearInterpolator()
            addUpdateListener {
                step(it.animatedValue as Float)
                v.invalidate()
            }
        }
        a.doOnEnd { if (anim === a) end() }
        anim = a
        a.start()
    }

    private fun add(): GlassView? {
        // Below the island (an accessibility overlay) when allowed; otherwise as accessibility overlay.
        val types = buildList {
            if (Settings.canDrawOverlays(ctx)) add(WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY)
            add(WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY)
        }
        for (type in types) {
            val p = WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.MATCH_PARENT,
                type,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                    WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
                    WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
                PixelFormat.TRANSLUCENT,
            ).apply {
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
                title = "DroidIsland glass"
            }
            val v = GlassView(ctx)
            try {
                wm.addView(v, p)
                view = v
                return v
            } catch (_: Exception) {
            }
        }
        return null
    }
}

/** Fully open angle and the defaults of Duo Fold Live's glass. */
private const val OPEN = 168f
private const val RESOLUTION = 0.5f // glass rendered at half resolution, then scaled up (Duo: 25–100 %)
private const val GLASS_STRENGTH = 0.4f // Duo: 40 % glass strength
private const val BLUR = 1.5f // Duo: 150 % blur
private const val SEAM = 0.07f // Duo: blur feathers 7 % beyond the hinge

private fun smoothstep(e0: Float, e1: Float, x: Float): Float {
    val t = ((x - e0) / (e1 - e0)).coerceIn(0f, 1f)
    return t * t * (3 - 2 * t)
}

@RequiresApi(33)
private class GlassView(ctx: Context) : View(ctx) {
    var mode = GlassOverlay.Mode.COVER
    var content: Bitmap? = null
        set(value) {
            if (value !== field) scene = null
            field = value
        }
    var angle = 0f
    var black = 0f
    var fade = 1f

    private var scene: Bitmap? = null
    private var shader: RuntimeShader? = null
    private var shaderFailed = false
    private var bound: Bitmap? = null
    private val node = RenderNode("DroidIsland glass").apply { setUseCompositingLayer(true, null) }
    private val glassPaint = Paint()
    private val bitmapPaint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val blackPaint = Paint().apply { color = Color.BLACK }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        when (mode) {
            GlassOverlay.Mode.COVER -> content?.let { tex ->
                val amount = (angle / 90f).coerceIn(0f, 1f)
                fill(canvas, 0f, w, h, smoothstep(0f, 0.035f, amount) * fade)
                glass(canvas, tex, inner = false, reflected = false, amount = amount,
                    radians = PI.toFloat() - angle.coerceIn(0f, 180f) * PI.toFloat() / 180f, alpha = fade)
            }
            GlassOverlay.Mode.INNER_OPEN -> content?.let { cover ->
                val amount = innerAmount()
                val alpha = smoothstep(0f, 0.3f, amount) * fade // dissolves shortly before fully open
                if (alpha > 0.003f) {
                    val s = scene(cover)
                    // Right half: the cover content, clean, continuing the cover screen.
                    bitmapPaint.alpha = (alpha * 255).toInt()
                    canvas.drawBitmap(s, Rect(s.width / 2, 0, s.width, s.height), RectF(w / 2, 0f, w, h), bitmapPaint)
                    fill(canvas, 0f, w / 2, h, alpha)
                    glass(canvas, s, inner = true, reflected = true, amount = amount, radians = amount * PI.toFloat() / 2, alpha = alpha)
                }
            }
            GlassOverlay.Mode.INNER_CLOSE -> content?.let { tex ->
                val amount = innerAmount()
                val alpha = smoothstep(0f, 0.035f, amount) * fade
                fill(canvas, 0f, w / 2, h, alpha)
                glass(canvas, tex, inner = true, reflected = false, amount = amount, radians = amount * PI.toFloat() / 2, alpha = alpha)
            }
            GlassOverlay.Mode.BLACK -> {}
        }
        if (black > 0f) fill(canvas, 0f, w, h, black)
    }

    /** 0 = fully open, 1 = folded to 90°. */
    private fun innerAmount() = ((OPEN - angle) / (OPEN - 90f)).coerceIn(0f, 1f)

    private fun fill(canvas: Canvas, left: Float, right: Float, h: Float, alpha: Float) {
        if (alpha <= 0.003f) return
        blackPaint.alpha = (alpha.coerceIn(0f, 1f) * 255).toInt()
        canvas.drawRect(left, 0f, right, h, blackPaint)
    }

    /** Inner-screen scene (half resolution): right half = cover content, left half = its reflection at the hinge. */
    private fun scene(cover: Bitmap): Bitmap {
        scene?.let { if (it.width == max(2, width / 2) && it.height == max(1, height / 2)) return it }
        val sw = max(2, width / 2)
        val sh = max(1, height / 2)
        val b = Bitmap.createBitmap(sw, sh, Bitmap.Config.ARGB_8888)
        val c = Canvas(b)
        c.drawColor(Color.BLACK)
        val half = RectF(sw / 2f, 0f, sw.toFloat(), sh.toFloat())
        val src = centerCrop(cover.width, cover.height, half.width(), half.height())
        val p = Paint(Paint.FILTER_BITMAP_FLAG)
        c.drawBitmap(cover, src, half, p)
        c.save()
        c.scale(-1f, 1f, sw / 2f, 0f)
        c.drawBitmap(cover, src, half, p)
        c.restore()
        scene = b
        return b
    }

    private fun centerCrop(bw: Int, bh: Int, dw: Float, dh: Float): Rect {
        val scale = max(dw / bw, dh / bh)
        val cw = (dw / scale).toInt().coerceIn(1, bw)
        val ch = (dh / scale).toInt().coerceIn(1, bh)
        val x = (bw - cw) / 2
        val y = (bh - ch) / 2
        return Rect(x, y, x + cw, y + ch)
    }

    private fun program(): RuntimeShader? {
        if (shaderFailed) return null
        shader?.let { return it }
        return try {
            RuntimeShader(DuoGlassShader.source).also { shader = it }
        } catch (e: Exception) {
            android.util.Log.w("DroidIsland", "Glass shader failed to compile", e)
            shaderFailed = true
            null
        }
    }

    private fun bind(s: RuntimeShader, tex: Bitmap) {
        if (bound === tex) return
        bound = tex
        s.setInputShader("content", BitmapShader(tex, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).apply {
            filterMode = BitmapShader.FILTER_MODE_LINEAR
        })
        var level = tex
        for (i in 1..7) {
            level = Bitmap.createScaledBitmap(level, max(1, level.width / 2), max(1, level.height / 2), true)
            val m = BitmapShader(level, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).apply {
                filterMode = BitmapShader.FILTER_MODE_LINEAR
                setLocalMatrix(Matrix().apply { setScale(tex.width.toFloat() / level.width, tex.height.toFloat() / level.height) })
            }
            s.setInputShader("mip$i", m)
        }
    }

    private fun RuntimeShader.u(name: String, vararg v: Float) {
        try {
            when (v.size) {
                1 -> setFloatUniform(name, v[0])
                2 -> setFloatUniform(name, v[0], v[1])
                else -> setFloatUniform(name, v)
            }
        } catch (_: IllegalArgumentException) {
        }
    }

    private fun glass(canvas: Canvas, tex: Bitmap, inner: Boolean, reflected: Boolean, amount: Float, radians: Float, alpha: Float) {
        if (alpha <= 0.003f) return
        val w = width.toFloat()
        val h = height.toFloat()
        val s = program()
        if (s == null) {
            // No shader: honest black shade towards the moving edge, as Duo's fallback.
            fill(canvas, 0f, if (inner) w / 2 else w, h, alpha * amount * 0.8f)
            return
        }
        bind(s, tex)
        val nw = max(1, (w * RESOLUTION).toInt())
        val nh = max(1, (h * RESOLUTION).toInt())
        s.u("texSize", tex.width.toFloat(), tex.height.toFloat())
        s.u("origin", 0f, 0f)
        s.u("extent", nw.toFloat(), nh.toFloat())
        s.u("sampleScale", 1f, 1f)
        s.u("sampleOffset", 0f, 0f)
        s.u("progress", amount)
        s.u("foldRadians", radians)
        s.u("inner", if (inner) 1f else 0f)
        s.u("fallback", 0f)
        s.u("horizontal", 0f)
        s.u("reverse", 0f)
        s.u("intensity", GLASS_STRENGTH)
        // The reference radius is 72 pixels of a full-size screenshot; ours is smaller.
        s.u("blurStrength", BLUR * tex.width / w)
        s.u("seamOffset", SEAM)
        s.u("reflectedCover", if (reflected) 1f else 0f)
        s.u("fillCoverHinge", 0f)
        s.u("appPreview", 0f)
        s.u("windowReveal", 1f)
        s.u("earlyStretch", if (inner) 0.9f else 2.7f)
        s.u("endStretch", if (inner) 0.6f else 1.25f)
        s.u("startupEasing", 1f)
        s.u("verticalCompression", if (inner) 0.4f else 0.9f)
        s.u("lightBlur", 1f)
        s.u("aaStrength", 0.2f)
        s.u("opaqueContent", 0f)
        glassPaint.shader = s
        glassPaint.alpha = (alpha.coerceIn(0f, 1f) * 255).toInt()
        if (canvas.isHardwareAccelerated) {
            node.setPosition(0, 0, nw, nh)
            val rc = node.beginRecording(nw, nh)
            try {
                rc.drawRect(0f, 0f, nw.toFloat(), nh.toFloat(), glassPaint)
            } finally {
                node.endRecording()
            }
            canvas.save()
            canvas.scale(w / nw, h / nh)
            canvas.drawRenderNode(node)
            canvas.restore()
        } else {
            canvas.save()
            canvas.scale(w / nw, h / nh)
            canvas.drawRect(0f, 0f, nw.toFloat(), nh.toFloat(), glassPaint)
            canvas.restore()
        }
    }
}

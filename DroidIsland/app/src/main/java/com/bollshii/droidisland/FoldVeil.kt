package com.bollshii.droidisland

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Shader
import android.view.View
import android.view.WindowManager
import android.view.animation.LinearInterpolator
import androidx.core.animation.doOnCancel
import androidx.core.animation.doOnEnd
import kotlin.math.pow

/**
 * Unfold transition over the whole inner screen, like the foldable iPhone concept: the side that
 * continues the cover screen (camera side, right) stays clear, the newly opened side starts as a dark,
 * translucent veil. The clear area then flows from the hinge across the screen with a soft gloss on its
 * edge, and the veil dissolves. The window never takes touches.
 */
class FoldVeil(private val ctx: Context, private val wm: WindowManager) {
    private var view: VeilView? = null
    private var animator: ValueAnimator? = null

    private val params = WindowManager.LayoutParams(
        WindowManager.LayoutParams.MATCH_PARENT,
        WindowManager.LayoutParams.MATCH_PARENT,
        WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
            WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
            WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
        PixelFormat.TRANSLUCENT,
    ).apply {
        layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
        title = "DroidIsland fold"
    }

    /** [onShown] runs right after the veil window was added (to put the island back on top). */
    fun play(durationMs: Long = 950, delayMs: Long = 150, onShown: () -> Unit = {}) {
        stop()
        val v = VeilView(ctx)
        try {
            wm.addView(v, params)
        } catch (_: Exception) {
            return
        }
        view = v
        onShown()
        animator = ValueAnimator.ofFloat(0f, 1f).apply {
            startDelay = delayMs // the inner screen is just turning on; the veil already dims the new side
            duration = durationMs
            interpolator = LinearInterpolator()
            addUpdateListener { v.progress = it.animatedValue as Float }
            doOnEnd { remove() }
            doOnCancel { remove() }
            start()
        }
    }

    /** Live mode: shows the veil at [progress] without its own animation; the hinge angle drives it via [progress]. */
    fun show(progress: Float) {
        stop()
        val v = VeilView(ctx)
        v.progress = progress
        try {
            wm.addView(v, params)
        } catch (_: Exception) {
            return
        }
        view = v
    }

    /** 0 = dark veil on the opened side, 1 = fully clear. Only has an effect while the veil is shown. */
    var progress: Float
        get() = view?.progress ?: 1f
        set(value) {
            view?.progress = value.coerceIn(0f, 1f)
        }

    val showing: Boolean get() = view != null

    fun stop() {
        animator?.cancel()
        animator = null
        remove()
    }

    private fun remove() {
        view?.let {
            try {
                wm.removeView(it)
            } catch (_: Exception) {
            }
        }
        view = null
    }

    private class VeilView(ctx: Context) : View(ctx) {
        var progress = 0f
            set(value) {
                field = value
                invalidate()
            }

        private val veil = Paint()
        private val gloss = Paint()

        override fun onDraw(canvas: Canvas) {
            val w = width.toFloat()
            val h = height.toFloat()
            if (w <= 0f) return
            val e = 1f - (1f - progress).pow(3) // ease out: fast start, gentle landing
            val soft = w * 0.24f
            // The clear edge starts at the hinge (middle) and flows past the far edge.
            val front = w * 0.5f - (w * 0.5f + soft * 1.3f) * e
            val fade = 1f - progress * progress
            val a = (0.8f * fade * 255).toInt()
            veil.shader = LinearGradient(
                front - soft, 0f, front + soft * 0.35f, 0f,
                Color.argb(a, 10, 10, 14), Color.argb(0, 10, 10, 14), Shader.TileMode.CLAMP,
            )
            canvas.drawRect(0f, 0f, w, h, veil)
            val g = (0.22f * fade * 255).toInt()
            gloss.shader = LinearGradient(
                front - soft * 0.7f, 0f, front + soft * 0.3f, 0f,
                intArrayOf(Color.argb(0, 255, 255, 255), Color.argb(g, 255, 255, 255), Color.argb(0, 255, 255, 255)),
                floatArrayOf(0f, 0.65f, 1f), Shader.TileMode.CLAMP,
            )
            canvas.drawRect(0f, 0f, w, h, gloss)
        }
    }
}

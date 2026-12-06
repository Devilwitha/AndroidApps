package com.bollshii.droidlink

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Context
import android.graphics.Path
import android.graphics.Point
import android.hardware.display.DisplayManager
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.util.Log
import android.view.Display
import android.view.KeyEvent
import android.view.accessibility.AccessibilityNodeInfo
import kotlin.math.abs
import kotlin.math.hypot

/**
 * Carries out the input from the PC. With Shizuku (shell rights) everything goes in as real input events, including
 * keyboard and controller; otherwise the accessibility service performs gestures, system actions and text input.
 */
class Control(private val ctx: Context) {
    private val dm = ctx.getSystemService(DisplayManager::class.java)

    /** Display size in pixels in the current rotation (the picture shows the whole display). */
    private fun displaySize(): Point = Point().also {
        @Suppress("DEPRECATION")
        dm.getDisplay(Display.DEFAULT_DISPLAY).getRealSize(it)
    }

    private val shizuku get() = ShizukuInput.service

    // Gesture being recorded for the accessibility path (performed when the finger is lifted).
    private var path: Path? = null
    private var startX = 0f
    private var startY = 0f
    private var lastX = 0f
    private var lastY = 0f
    private var startTime = 0L
    private var moved = 0f

    fun touch(action: Int, nx: Float, ny: Float) {
        val size = displaySize()
        val x = nx * (size.x - 1)
        val y = ny * (size.y - 1)
        val s = shizuku
        if (s != null) {
            try {
                s.touch(action, x, y)
                return
            } catch (e: Exception) {
                Log.w(TAG, "Shizuku touch", e)
            }
        }
        val a11y = ControlService.instance ?: return
        when (action) {
            0 -> {
                path = Path().apply { moveTo(x, y) }
                startX = x; startY = y; lastX = x; lastY = y
                startTime = SystemClock.uptimeMillis()
                moved = 0f
            }
            2 -> {
                val p = path ?: return
                moved += hypot(x - lastX, y - lastY)
                if (abs(x - lastX) + abs(y - lastY) >= 2f) {
                    p.lineTo(x, y)
                    lastX = x; lastY = y
                }
            }
            1 -> {
                val p = path ?: return
                path = null
                val elapsed = SystemClock.uptimeMillis() - startTime
                val tap = moved + hypot(x - startX, y - startY) < 24f
                val gesturePath = if (tap) Path().apply { moveTo(startX, startY) } else p.apply { lineTo(x, y) }
                val duration = when {
                    tap && elapsed < 450 -> 40L
                    else -> elapsed.coerceIn(60L, 20_000L)
                }
                a11y.dispatchGesture(
                    GestureDescription.Builder().addStroke(GestureDescription.StrokeDescription(gesturePath, 0, duration)).build(),
                    null, null,
                )
            }
        }
    }

    fun scroll(nx: Float, ny: Float, h: Float, v: Float) {
        val size = displaySize()
        val x = nx * (size.x - 1)
        val y = ny * (size.y - 1)
        val s = shizuku
        if (s != null) {
            try {
                s.scroll(x, y, h, v)
                return
            } catch (e: Exception) {
                Log.w(TAG, "Shizuku scroll", e)
            }
        }
        val a11y = ControlService.instance ?: return
        // A short swipe: wheel up moves the content down.
        val dist = (v * size.y / 6f).coerceIn(-size.y / 2f, size.y / 2f)
        val p = Path().apply { moveTo(x, y); lineTo(x, (y + dist).coerceIn(1f, size.y - 2f)) }
        a11y.dispatchGesture(GestureDescription.Builder().addStroke(GestureDescription.StrokeDescription(p, 0, 120)).build(), null, null)
    }

    fun key(action: Int, keyCode: Int, meta: Int) {
        val s = shizuku
        if (s != null) {
            try {
                s.key(if (action == 0) KeyEvent.ACTION_DOWN else KeyEvent.ACTION_UP, keyCode, meta)
                return
            } catch (e: Exception) {
                Log.w(TAG, "Shizuku key", e)
            }
        }
        if (action != 0) return
        // Without Shizuku: system keys as actions, editing keys on the focused text field.
        when (keyCode) {
            KeyEvent.KEYCODE_BACK, KeyEvent.KEYCODE_ESCAPE -> global(Protocol.ACTION_BACK)
            KeyEvent.KEYCODE_HOME, KeyEvent.KEYCODE_MOVE_HOME -> if (keyCode == KeyEvent.KEYCODE_HOME) global(Protocol.ACTION_HOME)
            KeyEvent.KEYCODE_APP_SWITCH -> global(Protocol.ACTION_RECENTS)
            KeyEvent.KEYCODE_DEL -> editText { old -> if (old.isEmpty()) old else old.substring(0, old.length - 1) }
            KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> imeEnter()
        }
    }

    fun text(t: String) {
        if (t.isEmpty()) return
        val s = shizuku
        if (s != null) {
            try {
                s.text(t)
                return
            } catch (e: Exception) {
                Log.w(TAG, "Shizuku text", e)
            }
        }
        editText { old -> old + t }
    }

    fun gamepad(buttons: Int, lx: Int, ly: Int, rx: Int, ry: Int, lt: Int, rt: Int, hat: Int) {
        // A controller needs shell rights (Shizuku): accessibility cannot send it.
        try {
            shizuku?.gamepad(buttons, lx, ly, rx, ry, lt, rt, hat)
        } catch (e: Exception) {
            Log.w(TAG, "Shizuku gamepad", e)
        }
    }

    fun global(action: Int) {
        val s = shizuku
        if (s != null && action in setOf(Protocol.ACTION_BACK, Protocol.ACTION_HOME, Protocol.ACTION_RECENTS, Protocol.ACTION_LOCK)) {
            val code = when (action) {
                Protocol.ACTION_BACK -> KeyEvent.KEYCODE_BACK
                Protocol.ACTION_HOME -> KeyEvent.KEYCODE_HOME
                Protocol.ACTION_RECENTS -> KeyEvent.KEYCODE_APP_SWITCH
                else -> KeyEvent.KEYCODE_SLEEP
            }
            try {
                s.key(KeyEvent.ACTION_DOWN, code, 0)
                s.key(KeyEvent.ACTION_UP, code, 0)
                return
            } catch (e: Exception) {
                Log.w(TAG, "Shizuku action", e)
            }
        }
        val a11y = ControlService.instance ?: return
        a11y.performGlobalAction(
            when (action) {
                Protocol.ACTION_BACK -> AccessibilityService.GLOBAL_ACTION_BACK
                Protocol.ACTION_HOME -> AccessibilityService.GLOBAL_ACTION_HOME
                Protocol.ACTION_RECENTS -> AccessibilityService.GLOBAL_ACTION_RECENTS
                Protocol.ACTION_NOTIFICATIONS -> AccessibilityService.GLOBAL_ACTION_NOTIFICATIONS
                Protocol.ACTION_QUICK_SETTINGS -> AccessibilityService.GLOBAL_ACTION_QUICK_SETTINGS
                Protocol.ACTION_POWER_DIALOG -> AccessibilityService.GLOBAL_ACTION_POWER_DIALOG
                Protocol.ACTION_LOCK -> AccessibilityService.GLOBAL_ACTION_LOCK_SCREEN
                else -> return
            }
        )
    }

    /** Changes the text of the focused input field (accessibility path). */
    private fun editText(change: (String) -> String) {
        val a11y = ControlService.instance ?: return
        val node = a11y.rootInActiveWindow?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT) ?: return
        if (!node.isEditable) return
        val old = if (node.isShowingHintText) "" else node.text?.toString().orEmpty()
        val new = change(old)
        node.performAction(
            AccessibilityNodeInfo.ACTION_SET_TEXT,
            Bundle().apply { putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, new) },
        )
        node.performAction(
            AccessibilityNodeInfo.ACTION_SET_SELECTION,
            Bundle().apply {
                putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, new.length)
                putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, new.length)
            },
        )
    }

    private fun imeEnter() {
        val a11y = ControlService.instance ?: return
        val node = a11y.rootInActiveWindow?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT) ?: return
        if (Build.VERSION.SDK_INT >= 30) node.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)
    }

    companion object {
        private const val TAG = "DroidLink"
    }
}

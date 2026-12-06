package com.bollshii.droidlink

import android.os.SystemClock
import android.util.Log
import android.view.InputDevice
import android.view.InputEvent
import android.view.KeyCharacterMap
import android.view.KeyEvent
import android.view.MotionEvent
import java.io.FileOutputStream
import java.lang.reflect.Method
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.system.exitProcess

/**
 * Runs as the shell user in a process started by Shizuku (not in the app). Injects touch, keys and text through
 * the system's InputManager and creates a real game controller through /dev/uhid (like scrcpy), so games see it
 * as a gamepad.
 */
class InputUserService : IInputService.Stub() {
    private val manager: Any
    private val inject: Method

    private var touchDown = 0L
    private var uhid: FileOutputStream? = null
    private var lastPad = ByteArray(0)

    init {
        // Android 14+: InputManagerGlobal; before: InputManager.getInstance() (both hidden).
        val cls = try {
            Class.forName("android.hardware.input.InputManagerGlobal")
        } catch (_: ClassNotFoundException) {
            Class.forName("android.hardware.input.InputManager")
        }
        manager = cls.getMethod("getInstance").invoke(null)!!
        inject = cls.getMethod("injectInputEvent", InputEvent::class.java, Int::class.javaPrimitiveType)
        openUhid()
    }

    private fun send(event: InputEvent) {
        try {
            inject.invoke(manager, event, 0) // INJECT_INPUT_EVENT_MODE_ASYNC
        } catch (e: Exception) {
            Log.w(TAG, "inject", e)
        }
    }

    override fun touch(action: Int, x: Float, y: Float) {
        val now = SystemClock.uptimeMillis()
        val a = when (action) {
            0 -> { touchDown = now; MotionEvent.ACTION_DOWN }
            1 -> MotionEvent.ACTION_UP
            else -> MotionEvent.ACTION_MOVE
        }
        if (touchDown == 0L) touchDown = now
        val props = arrayOf(MotionEvent.PointerProperties().apply { id = 0; toolType = MotionEvent.TOOL_TYPE_FINGER })
        val coords = arrayOf(MotionEvent.PointerCoords().apply { this.x = x; this.y = y; pressure = if (a == MotionEvent.ACTION_UP) 0f else 1f; size = 1f })
        val e = MotionEvent.obtain(touchDown, now, a, 1, props, coords, 0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0)
        send(e)
        e.recycle()
        if (a == MotionEvent.ACTION_UP) touchDown = 0L
    }

    override fun key(action: Int, keyCode: Int, metaState: Int) {
        val now = SystemClock.uptimeMillis()
        send(
            KeyEvent(now, now, action, keyCode, 0, metaState, KeyCharacterMap.VIRTUAL_KEYBOARD, 0, 0, InputDevice.SOURCE_KEYBOARD)
        )
    }

    override fun text(text: String) {
        val map = KeyCharacterMap.load(KeyCharacterMap.VIRTUAL_KEYBOARD)
        for (ch in text) {
            val events = map.getEvents(charArrayOf(ch))
            if (events != null) {
                events.forEach { send(KeyEvent.changeTimeRepeat(it, SystemClock.uptimeMillis(), 0)) }
            } else {
                // Characters the keyboard map cannot type (e.g. emoji): as one "multiple" key event.
                send(KeyEvent(SystemClock.uptimeMillis(), ch.toString(), KeyCharacterMap.VIRTUAL_KEYBOARD, 0))
            }
        }
    }

    override fun scroll(x: Float, y: Float, h: Float, v: Float) {
        val now = SystemClock.uptimeMillis()
        val props = arrayOf(MotionEvent.PointerProperties().apply { id = 0; toolType = MotionEvent.TOOL_TYPE_MOUSE })
        val coords = arrayOf(MotionEvent.PointerCoords().apply {
            this.x = x; this.y = y
            setAxisValue(MotionEvent.AXIS_HSCROLL, h)
            setAxisValue(MotionEvent.AXIS_VSCROLL, v)
        })
        val e = MotionEvent.obtain(now, now, MotionEvent.ACTION_SCROLL, 1, props, coords, 0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_MOUSE, 0)
        send(e)
        e.recycle()
    }

    override fun gamepad(buttons: Int, lx: Int, ly: Int, rx: Int, ry: Int, lt: Int, rt: Int, hat: Int) {
        val out = uhid
        if (out != null) {
            val report = ByteBuffer.allocate(15).order(ByteOrder.LITTLE_ENDIAN).apply {
                putShort(lx.toShort()); putShort(ly.toShort()); putShort(rx.toShort()); putShort(ry.toShort())
                putShort(lt.toShort()); putShort(rt.toShort())
                putShort(buttons.toShort())
                put((hat and 0x0f).toByte())
            }.array()
            if (report.contentEquals(lastPad)) return
            lastPad = report
            try {
                out.write(uhidEvent(UHID_INPUT2, ByteBuffer.allocate(2 + 4096).order(ByteOrder.LITTLE_ENDIAN).apply {
                    putShort(report.size.toShort()); put(report)
                }.array()))
                return
            } catch (e: Exception) {
                Log.w(TAG, "uhid input", e)
                uhid = null
            }
        }
        fallbackGamepad(buttons)
    }

    private var lastButtons = 0

    /** Without UHID: buttons as gamepad key events (games that need a real controller ignore them). */
    private fun fallbackGamepad(buttons: Int) {
        val changed = buttons xor lastButtons
        lastButtons = buttons
        if (changed == 0) return
        val keys = mapOf(
            Protocol.BTN_A to KeyEvent.KEYCODE_BUTTON_A, Protocol.BTN_B to KeyEvent.KEYCODE_BUTTON_B,
            Protocol.BTN_X to KeyEvent.KEYCODE_BUTTON_X, Protocol.BTN_Y to KeyEvent.KEYCODE_BUTTON_Y,
            Protocol.BTN_L1 to KeyEvent.KEYCODE_BUTTON_L1, Protocol.BTN_R1 to KeyEvent.KEYCODE_BUTTON_R1,
            Protocol.BTN_L2 to KeyEvent.KEYCODE_BUTTON_L2, Protocol.BTN_R2 to KeyEvent.KEYCODE_BUTTON_R2,
            Protocol.BTN_SELECT to KeyEvent.KEYCODE_BUTTON_SELECT, Protocol.BTN_START to KeyEvent.KEYCODE_BUTTON_START,
            Protocol.BTN_MODE to KeyEvent.KEYCODE_BUTTON_MODE, Protocol.BTN_L3 to KeyEvent.KEYCODE_BUTTON_THUMBL,
            Protocol.BTN_R3 to KeyEvent.KEYCODE_BUTTON_THUMBR,
        )
        val now = SystemClock.uptimeMillis()
        for ((bit, code) in keys) {
            if (changed and bit == 0) continue
            val action = if (buttons and bit != 0) KeyEvent.ACTION_DOWN else KeyEvent.ACTION_UP
            send(KeyEvent(now, now, action, code, 0, 0, KeyCharacterMap.VIRTUAL_KEYBOARD, 0, 0, InputDevice.SOURCE_GAMEPAD))
        }
    }

    override fun hasUhidGamepad(): Boolean = uhid != null

    /** Creates the virtual controller (HID gamepad: 4 stick axes, 2 triggers, 16 buttons, hat). */
    private fun openUhid() {
        try {
            val out = FileOutputStream("/dev/uhid")
            val req = ByteBuffer.allocate(128 + 64 + 64 + 2 + 2 + 4 + 4 + 4 + 4 + 4096).order(ByteOrder.LITTLE_ENDIAN)
            req.put("DroidLink Controller".toByteArray().copyOf(128))
            req.put(ByteArray(64)) // phys
            req.put("droidlink".toByteArray().copyOf(64)) // uniq
            req.putShort(DESCRIPTOR.size.toShort())
            req.putShort(0x03) // BUS_USB
            req.putInt(0x045e) // vendor/product of an Xbox 360 controller: Android picks its key layout
            req.putInt(0x028e)
            req.putInt(0x0114)
            req.putInt(0)
            req.put(DESCRIPTOR)
            out.write(uhidEvent(UHID_CREATE2, req.array()))
            uhid = out
            Log.i(TAG, "UHID-Controller angelegt")
        } catch (e: Exception) {
            Log.w(TAG, "/dev/uhid nicht verfügbar – Controller als Tasten-Ereignisse", e)
            uhid = null
        }
    }

    private fun uhidEvent(type: Int, payload: ByteArray): ByteArray =
        ByteBuffer.allocate(4 + payload.size).order(ByteOrder.LITTLE_ENDIAN).putInt(type).put(payload).array()

    override fun destroy() {
        try {
            uhid?.write(uhidEvent(UHID_DESTROY, ByteArray(0)))
            uhid?.close()
        } catch (_: Exception) {
        }
        exitProcess(0)
    }

    companion object {
        private const val TAG = "DroidLink"
        private const val UHID_DESTROY = 1
        private const val UHID_CREATE2 = 11
        private const val UHID_INPUT2 = 12

        /**
         * Axes like the Xbox 360 driver reports them (sticks X/Y and Rx/Ry, triggers Z and Rz): with the Xbox 360
         * vendor/product id Android's key layout then maps them to the right gamepad axes.
         */
        private val DESCRIPTOR = byteArrayOf(
            0x05, 0x01, // Usage Page (Generic Desktop)
            0x09, 0x05, // Usage (Game Pad)
            0xA1.toByte(), 0x01, // Collection (Application)
            0xA1.toByte(), 0x00, //   Collection (Physical)
            0x09, 0x30, 0x09, 0x31, 0x09, 0x33, 0x09, 0x34, // X, Y (left stick), Rx, Ry (right stick)
            0x15, 0x00, // Logical Minimum (0)
            0x27, 0xFF.toByte(), 0xFF.toByte(), 0x00, 0x00, // Logical Maximum (65535)
            0x75, 0x10, 0x95.toByte(), 0x04, // 4 × 16 bit
            0x81.toByte(), 0x02, // Input (Data, Var, Abs)
            0x09, 0x32, 0x09, 0x35, // Z (left trigger), Rz (right trigger)
            0x15, 0x00, 0x26, 0xFF.toByte(), 0x7F, // 0..32767
            0x75, 0x10, 0x95.toByte(), 0x02, 0x81.toByte(), 0x02,
            0xC0.toByte(), //   End Collection
            0x05, 0x09, // Usage Page (Button)
            0x19, 0x01, 0x29, 0x10, // Buttons 1..16
            0x15, 0x00, 0x25, 0x01, 0x75, 0x01, 0x95.toByte(), 0x10, 0x81.toByte(), 0x02,
            0x05, 0x01, // Usage Page (Generic Desktop)
            0x09, 0x39, // Usage (Hat switch)
            0x15, 0x01, 0x25, 0x08, // 1..8
            0x35, 0x00, 0x46, 0x3B, 0x01, // 0..315 degrees
            0x65, 0x14, // Unit (degrees)
            0x75, 0x04, 0x95.toByte(), 0x01, 0x81.toByte(), 0x42, // 4 bit, null state
            0x75, 0x04, 0x95.toByte(), 0x01, 0x81.toByte(), 0x01, // padding
            0xC0.toByte(), // End Collection
        )
    }
}

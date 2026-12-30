package com.bollshii.droidlink

import android.view.KeyEvent
import java.io.DataInputStream
import java.io.IOException
import kotlin.math.roundToInt

/**
 * "PC steuern": this phone shows and controls a Windows PC (DroidLink.exe --share). The protocol is described at the
 * top of DroidLink/windows/Desk.cs; the constants and the byte layout here are the same. After the TLS handshake and
 * the line "DESK 1 …" both sides send messages [type u8][length u32][payload], big-endian.
 */
object DeskProtocol {
    const val PORT = 50510
    const val DISCOVERY_PORT = 50511
    const val HELLO = "DROIDLINK-PC"
    const val VERSION = 1

    // PC → phone
    const val S_INFO = 1
    const val S_SCREEN = 2
    const val S_FRAME = 3
    const val S_CURSOR = 4
    const val S_AUDIO_FORMAT = 5
    const val S_AUDIO = 6
    const val S_PONG = 7

    // phone → PC
    const val C_MOVE = 1
    const val C_BUTTON = 2
    const val C_WHEEL = 3
    const val C_KEY = 4
    const val C_TEXT = 5
    const val C_CONFIG = 6
    const val C_ACK = 7
    const val C_PING = 8
    const val C_REL = 9
    const val C_ACTION = 10

    const val INFO_OK = 0
    const val INFO_NO_SCREEN = 1
    const val INFO_DISCONNECTED = 2
    const val INFO_NO_SOUND = 3
    const val INFO_LOCKED = 4

    const val CODEC_OFF = 0
    const val CODEC_PCM = 1
    const val CODEC_ADPCM = 2

    const val ACTION_CONSOLE = 1
    const val ACTION_LOCK = 2

    const val BUTTON_LEFT = 0
    const val BUTTON_RIGHT = 1
    const val BUTTON_MIDDLE = 2

    const val MAX_MESSAGE = 1 shl 20

    // ---- building messages

    fun msg(type: Int, payload: ByteArray): ByteArray {
        val b = ByteArray(5 + payload.size)
        b[0] = type.toByte()
        putU32(b, 1, payload.size)
        System.arraycopy(payload, 0, b, 5, payload.size)
        return b
    }

    fun putU16(b: ByteArray, i: Int, v: Int) {
        b[i] = (v shr 8).toByte()
        b[i + 1] = v.toByte()
    }

    fun putU32(b: ByteArray, i: Int, v: Int) {
        b[i] = (v shr 24).toByte()
        b[i + 1] = (v shr 16).toByte()
        b[i + 2] = (v shr 8).toByte()
        b[i + 3] = v.toByte()
    }

    fun u16(b: ByteArray, i: Int) = (b[i].toInt() and 255) shl 8 or (b[i + 1].toInt() and 255)
    fun i16(b: ByteArray, i: Int) = u16(b, i).toShort().toInt()
    fun u32(b: ByteArray, i: Int) =
        (b[i].toInt() and 255) shl 24 or ((b[i + 1].toInt() and 255) shl 16) or ((b[i + 2].toInt() and 255) shl 8) or (b[i + 3].toInt() and 255)

    /** 0..1 → 0..65535 across the shown monitor. */
    fun norm(v: Float): Int = (v.coerceIn(0f, 1f) * 65535f).roundToInt()

    fun move(x: Float, y: Float) = msg(C_MOVE, ByteArray(4).also { putU16(it, 0, norm(x)); putU16(it, 2, norm(y)) })
    fun button(button: Int, down: Boolean) = msg(C_BUTTON, byteArrayOf(button.toByte(), if (down) 1 else 0))
    fun wheel(vertical: Int, horizontal: Int) =
        msg(C_WHEEL, ByteArray(4).also { putU16(it, 0, vertical and 0xFFFF); putU16(it, 2, horizontal and 0xFFFF) })
    fun key(vk: Int, down: Boolean) = msg(C_KEY, ByteArray(3).also { putU16(it, 0, vk); it[2] = if (down) 1 else 0 })
    fun text(t: String) = msg(C_TEXT, t.toByteArray(Charsets.UTF_8))
    fun config(edge: Int, quality: Int, fps: Int, codec: Int, monitor: Int) = msg(
        C_CONFIG,
        ByteArray(6).also { putU16(it, 0, edge); it[2] = quality.toByte(); it[3] = fps.toByte(); it[4] = codec.toByte(); it[5] = monitor.toByte() },
    )
    fun ack(seq: Int) = msg(C_ACK, ByteArray(4).also { putU32(it, 0, seq) })
    fun ping(v: Int) = msg(C_PING, ByteArray(4).also { putU32(it, 0, v) })
    fun rel(dx: Int, dy: Int) = msg(C_REL, ByteArray(4).also { putU16(it, 0, dx and 0xFFFF); putU16(it, 2, dy and 0xFFFF) })
    fun action(a: Int) = msg(C_ACTION, byteArrayOf(a.toByte()))

    /** One message from the PC: type and payload; null at the end of the stream. */
    fun read(input: DataInputStream): Pair<Int, ByteArray>? {
        val type = input.read()
        if (type < 0) return null
        val len = input.readInt()
        if (len < 0 || len > MAX_MESSAGE) throw IOException("Nachricht zu groß ($len)")
        val p = ByteArray(len)
        input.readFully(p)
        return type to p
    }

    // ---- finding PCs

    data class Found(val deskId: String, val port: Int, val name: String)

    /** "DROIDLINK-PC|<pc-id>|<port>|<name>" (answer to the network search). */
    fun parseDiscovery(answer: String): Found? {
        val p = answer.trim().split('|')
        if (p.size < 4 || p[0] != HELLO) return null
        val port = p[2].toIntOrNull() ?: return null
        return Found(p[1].lowercase(), port, p.drop(3).joinToString("|"))
    }

    data class HubPc(val hubId: String, val deskId: String, val name: String)

    /** "HOST <pc-id> <desk-id> <name>" (answer of the remote access server to DESKS). */
    fun parseHost(line: String): HubPc? {
        val p = line.split(' ')
        if (p.size < 4 || p[0] != "HOST") return null
        return HubPc(p[1].lowercase(), p[2].lowercase(), Remote.rest(line, 3))
    }

    // ---- sound

    /** IMA ADPCM like Adpcm in Desk.cs: block [pred i16][index u8] left and right, then one byte per frame (low nibble left). */
    object Adpcm {
        private val steps = intArrayOf(
            7, 8, 9, 10, 11, 12, 13, 14, 16, 17, 19, 21, 23, 25, 28, 31, 34, 37, 41, 45, 50, 55, 60, 66, 73, 80, 88, 97, 107, 118, 130, 143,
            157, 173, 190, 209, 230, 253, 279, 307, 337, 371, 408, 449, 494, 544, 598, 658, 724, 796, 876, 963, 1060, 1166, 1282, 1411, 1552,
            1707, 1878, 2066, 2272, 2499, 2749, 3024, 3327, 3660, 4026, 4428, 4871, 5358, 5894, 6484, 7132, 7845, 8630, 9493, 10442, 11487,
            12635, 13899, 15289, 16818, 18500, 20350, 22385, 24623, 27086, 29794, 32767,
        )
        private val indexStep = intArrayOf(-1, -1, -1, -1, 2, 4, 6, 8, -1, -1, -1, -1, 2, 4, 6, 8)

        private class State(var predictor: Int, var index: Int)

        private fun decode(s: State, code: Int): Int {
            val step = steps[s.index]
            var delta = step shr 3
            if (code and 4 != 0) delta += step
            if (code and 2 != 0) delta += step shr 1
            if (code and 1 != 0) delta += step shr 2
            s.predictor = (if (code and 8 != 0) s.predictor - delta else s.predictor + delta).coerceIn(-32768, 32767)
            s.index = (s.index + indexStep[code]).coerceIn(0, 88)
            return s.predictor
        }

        /** Interleaved stereo samples of one block. */
        fun decodeStereo(b: ByteArray): ShortArray {
            if (b.size < 6) return ShortArray(0)
            val l = State(i16(b, 0), (b[2].toInt() and 255).coerceIn(0, 88))
            val r = State(i16(b, 3), (b[5].toInt() and 255).coerceIn(0, 88))
            val frames = b.size - 6
            val out = ShortArray(frames * 2)
            for (i in 0 until frames) {
                val v = b[6 + i].toInt() and 255
                out[2 * i] = decode(l, v and 15).toShort()
                out[2 * i + 1] = decode(r, v shr 4).toShort()
            }
            return out
        }
    }

    /** PCM s16le (as Windows sends it) → samples. */
    fun pcm(b: ByteArray): ShortArray {
        val out = ShortArray(b.size / 2)
        for (i in out.indices) out[i] = ((b[2 * i].toInt() and 255) or (b[2 * i + 1].toInt() shl 8)).toShort()
        return out
    }

    // ---- keys

    const val VK_BACK = 0x08
    const val VK_TAB = 0x09
    const val VK_RETURN = 0x0D
    const val VK_ESCAPE = 0x1B
    const val VK_SPACE = 0x20
    const val VK_PRIOR = 0x21
    const val VK_NEXT = 0x22
    const val VK_END = 0x23
    const val VK_HOME = 0x24
    const val VK_LEFT = 0x25
    const val VK_UP = 0x26
    const val VK_RIGHT = 0x27
    const val VK_DOWN = 0x28
    const val VK_SNAPSHOT = 0x2C
    const val VK_INSERT = 0x2D
    const val VK_DELETE = 0x2E
    const val VK_LWIN = 0x5B
    const val VK_APPS = 0x5D
    const val VK_F1 = 0x70
    const val VK_LSHIFT = 0xA0
    const val VK_RSHIFT = 0xA1
    const val VK_LCONTROL = 0xA2
    const val VK_RCONTROL = 0xA3
    const val VK_LMENU = 0xA4
    const val VK_RMENU = 0xA5

    /** Android key code → Windows virtual-key code, 0 if there is none (the PC's layout decides about punctuation). */
    fun vk(keyCode: Int): Int = when (keyCode) {
        in KeyEvent.KEYCODE_A..KeyEvent.KEYCODE_Z -> 0x41 + keyCode - KeyEvent.KEYCODE_A
        in KeyEvent.KEYCODE_0..KeyEvent.KEYCODE_9 -> 0x30 + keyCode - KeyEvent.KEYCODE_0
        in KeyEvent.KEYCODE_F1..KeyEvent.KEYCODE_F12 -> VK_F1 + keyCode - KeyEvent.KEYCODE_F1
        in KeyEvent.KEYCODE_NUMPAD_0..KeyEvent.KEYCODE_NUMPAD_9 -> 0x60 + keyCode - KeyEvent.KEYCODE_NUMPAD_0
        KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> VK_RETURN
        KeyEvent.KEYCODE_DEL -> VK_BACK
        KeyEvent.KEYCODE_FORWARD_DEL -> VK_DELETE
        KeyEvent.KEYCODE_TAB -> VK_TAB
        KeyEvent.KEYCODE_SPACE -> VK_SPACE
        KeyEvent.KEYCODE_ESCAPE -> VK_ESCAPE
        KeyEvent.KEYCODE_DPAD_UP -> VK_UP
        KeyEvent.KEYCODE_DPAD_DOWN -> VK_DOWN
        KeyEvent.KEYCODE_DPAD_LEFT -> VK_LEFT
        KeyEvent.KEYCODE_DPAD_RIGHT -> VK_RIGHT
        KeyEvent.KEYCODE_MOVE_HOME -> VK_HOME
        KeyEvent.KEYCODE_MOVE_END -> VK_END
        KeyEvent.KEYCODE_PAGE_UP -> VK_PRIOR
        KeyEvent.KEYCODE_PAGE_DOWN -> VK_NEXT
        KeyEvent.KEYCODE_INSERT -> VK_INSERT
        KeyEvent.KEYCODE_SHIFT_LEFT -> VK_LSHIFT
        KeyEvent.KEYCODE_SHIFT_RIGHT -> VK_RSHIFT
        KeyEvent.KEYCODE_CTRL_LEFT -> VK_LCONTROL
        KeyEvent.KEYCODE_CTRL_RIGHT -> VK_RCONTROL
        KeyEvent.KEYCODE_ALT_LEFT -> VK_LMENU
        KeyEvent.KEYCODE_ALT_RIGHT -> VK_RMENU
        KeyEvent.KEYCODE_META_LEFT -> VK_LWIN
        KeyEvent.KEYCODE_META_RIGHT -> 0x5C
        KeyEvent.KEYCODE_MENU -> VK_APPS
        KeyEvent.KEYCODE_CAPS_LOCK -> 0x14
        KeyEvent.KEYCODE_NUM_LOCK -> 0x90
        KeyEvent.KEYCODE_SCROLL_LOCK -> 0x91
        KeyEvent.KEYCODE_SYSRQ -> VK_SNAPSHOT
        KeyEvent.KEYCODE_BREAK -> 0x13
        KeyEvent.KEYCODE_COMMA -> 0xBC
        KeyEvent.KEYCODE_PERIOD -> 0xBE
        KeyEvent.KEYCODE_MINUS -> 0xBD
        KeyEvent.KEYCODE_EQUALS, KeyEvent.KEYCODE_PLUS -> 0xBB
        KeyEvent.KEYCODE_LEFT_BRACKET -> 0xDB
        KeyEvent.KEYCODE_RIGHT_BRACKET -> 0xDD
        KeyEvent.KEYCODE_BACKSLASH -> 0xDC
        KeyEvent.KEYCODE_SEMICOLON -> 0xBA
        KeyEvent.KEYCODE_APOSTROPHE -> 0xDE
        KeyEvent.KEYCODE_SLASH -> 0xBF
        KeyEvent.KEYCODE_GRAVE -> 0xC0
        KeyEvent.KEYCODE_NUMPAD_DIVIDE -> 0x6F
        KeyEvent.KEYCODE_NUMPAD_MULTIPLY -> 0x6A
        KeyEvent.KEYCODE_NUMPAD_SUBTRACT -> 0x6D
        KeyEvent.KEYCODE_NUMPAD_ADD -> 0x6B
        KeyEvent.KEYCODE_NUMPAD_DOT -> 0x6E
        KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> 0xB3
        KeyEvent.KEYCODE_MEDIA_NEXT -> 0xB0
        KeyEvent.KEYCODE_MEDIA_PREVIOUS -> 0xB1
        KeyEvent.KEYCODE_MEDIA_STOP -> 0xB2
        else -> 0
    }

    /** Key for a typed character while Ctrl/Alt/Win is held (letters, digits, space), 0 = send as text. */
    fun vkForChar(c: Char): Int = when (c) {
        in 'a'..'z' -> 0x41 + (c - 'a')
        in 'A'..'Z' -> 0x41 + (c - 'A')
        in '0'..'9' -> 0x30 + (c - '0')
        ' ' -> VK_SPACE
        '\n' -> VK_RETURN
        '\t' -> VK_TAB
        else -> 0
    }
}

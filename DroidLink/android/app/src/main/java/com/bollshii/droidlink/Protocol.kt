package com.bollshii.droidlink

/**
 * DroidLink's own transmission (same constants in windows/DroidLink.cs). TCP, big-endian.
 *
 * Handshake: client sends "DROIDLINK 1 <pin>\n" (PIN not needed for connections over adb forward, which come
 * from 127.0.0.1); the phone answers "OK <width> <height> <name>\n" or "ERR <text>\n".
 * Phone → PC: [MSG_FRAME u8][length u32][JPEG].
 * PC → phone: one type byte, then the fields listed below.
 * Discovery: UDP "DROIDLINK?" to port DISCOVERY_PORT, answer "DROIDLINK|<name>|<port>|<pin required 0/1>".
 */
object Protocol {
    const val PORT = 50505
    const val DISCOVERY_PORT = 50506
    const val HELLO = "DROIDLINK"
    const val VERSION = 1

    const val MSG_FRAME = 1

    /** action u8 (0 down, 1 up, 2 move), x u16, y u16 (0..65535 across the picture). */
    const val C_TOUCH = 1
    /** action u8 (0 down, 1 up), Android key code u16, meta state u16. */
    const val C_KEY = 2
    /** length u16, UTF-8 text. */
    const val C_TEXT = 3
    /** x u16, y u16, horizontal i16, vertical i16 (wheel steps × 100). */
    const val C_SCROLL = 4
    /** buttons u32, lx ly rx ry u16 (0..65535), lt rt u16 (0..32767), hat u8 (0 none, 1..8 clockwise from up). */
    const val C_GAMEPAD = 5
    /** action u8: see ACTION_*. */
    const val C_ACTION = 6
    /** longer edge u16 (0 = full), JPEG quality u8, frames per second u8. */
    const val C_CONFIG = 7
    const val C_PING = 8
    /** No fields: end the transmission on the phone (screen capture off, every PC disconnected). */
    const val C_STOP = 9

    const val ACTION_BACK = 1
    const val ACTION_HOME = 2
    const val ACTION_RECENTS = 3
    const val ACTION_NOTIFICATIONS = 4
    const val ACTION_QUICK_SETTINGS = 5
    const val ACTION_POWER_DIALOG = 6
    const val ACTION_LOCK = 7

    // Controller buttons (bit = HID button number - 1, the order Linux maps to BTN_A, BTN_B, …).
    const val BTN_A = 1 shl 0
    const val BTN_B = 1 shl 1
    const val BTN_X = 1 shl 3
    const val BTN_Y = 1 shl 4
    const val BTN_L1 = 1 shl 6
    const val BTN_R1 = 1 shl 7
    const val BTN_L2 = 1 shl 8
    const val BTN_R2 = 1 shl 9
    const val BTN_SELECT = 1 shl 10
    const val BTN_START = 1 shl 11
    const val BTN_MODE = 1 shl 12
    const val BTN_L3 = 1 shl 13
    const val BTN_R3 = 1 shl 14
}

package com.bollshii.droidlink

import android.view.KeyEvent
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** "PC steuern": the same bytes as DroidLink.exe (DeskSelfTest in windows/DeskUi.cs checks its side). */
class DeskTest {
    private fun bytes(vararg v: Int) = ByteArray(v.size) { v[it].toByte() }

    @Test
    fun messagesLikeThePc() {
        assertArrayEquals(bytes(1, 0, 0, 0, 4, 0x80, 0x00, 0x40, 0x00), DeskProtocol.move(0.5f, 0.25f))
        assertArrayEquals(bytes(6, 0, 0, 0, 6, 0x05, 0x00, 70, 30, 2, 1), DeskProtocol.config(1280, 70, 30, 2, 1))
        assertArrayEquals(bytes(3, 0, 0, 0, 4, 0xFF, 0x88, 0, 0), DeskProtocol.wheel(-120, 0))
        assertArrayEquals(bytes(2, 0, 0, 0, 2, 1, 1), DeskProtocol.button(DeskProtocol.BUTTON_RIGHT, true))
        assertArrayEquals(bytes(4, 0, 0, 0, 3, 0, 0x0D, 0), DeskProtocol.key(DeskProtocol.VK_RETURN, false))
        assertArrayEquals(bytes(9, 0, 0, 0, 4, 0xFF, 0xF6, 0, 15), DeskProtocol.rel(-10, 15))
        assertArrayEquals(bytes(5, 0, 0, 0, 3, 'H'.code, 0xC3, 0xA4), DeskProtocol.text("Hä"))
        assertArrayEquals(bytes(7, 0, 0, 0, 4, 0, 0, 1, 2), DeskProtocol.ack(258))
        assertEquals(65535, DeskProtocol.norm(1.5f))
        assertEquals(0, DeskProtocol.norm(-1f))
    }

    @Test
    fun adpcmLikeThePc() {
        // DroidLink.exe --desk-vector: the PC's block for a fixed test tone and what its decoder makes of it.
        val block = hex("0000000000007077777777777777279080919091a0a0a1a1b0b1b0b1b0c0a1a0909880080829")
        val decoded = hex(
            "00000b000b002900290068006800f000f000150215028c048c04d909d90937153715551dd616e71850189017561ce8138e1d9410e2208e0de421f908ce22cf044d250501932794fd432833f9232a38f5b42a99f1412c50eeb92c52eb262dd3e7502e7ae5aa2e57e3fc2e2de2b22e1ee1f62ecce0b92e16e1812e5ae1e82d8ee2"
        )
        val samples = DeskProtocol.Adpcm.decodeStereo(block)
        assertEquals(64, samples.size)
        assertArrayEquals(DeskProtocol.pcm(decoded), samples)
        assertEquals(0, DeskProtocol.Adpcm.decodeStereo(ByteArray(3)).size)
    }

    @Test
    fun pcmLittleEndian() {
        assertArrayEquals(shortArrayOf(1, -2, 0x1234), DeskProtocol.pcm(bytes(1, 0, 0xFE, 0xFF, 0x34, 0x12)))
    }

    @Test
    fun findingPcs() {
        val f = DeskProtocol.parseDiscovery("DROIDLINK-PC|0123456789ABCDEF|50510|Büro-PC")
        assertEquals(DeskProtocol.Found("0123456789abcdef", 50510, "Büro-PC"), f)
        assertNull(DeskProtocol.parseDiscovery("DROIDLINK|Galaxy|50505|1"))
        assertNull(DeskProtocol.parseDiscovery("DROIDLINK-PC|id|x|name"))
        val h = DeskProtocol.parseHost("HOST aabbccddeeff0011 0123456789abcdef WIN SERVER 2022")
        assertEquals(DeskProtocol.HubPc("aabbccddeeff0011", "0123456789abcdef", "WIN SERVER 2022"), h)
        assertNull(DeskProtocol.parseHost("END"))
        assertEquals("192.168.1.20" to DeskProtocol.PORT, Desk.parseAddress("192.168.1.20"))
        assertEquals("pc.example" to 1234, Desk.parseAddress("pc.example:1234"))
        assertEquals("fe80::1" to 50510, Desk.parseAddress("[fe80::1]:50510"))
    }

    @Test
    fun keysToWindows() {
        assertEquals(0x41, DeskProtocol.vk(KeyEvent.KEYCODE_A))
        assertEquals(0x5A, DeskProtocol.vk(KeyEvent.KEYCODE_Z))
        assertEquals(0x39, DeskProtocol.vk(KeyEvent.KEYCODE_9))
        assertEquals(0x7B, DeskProtocol.vk(KeyEvent.KEYCODE_F12))
        assertEquals(DeskProtocol.VK_BACK, DeskProtocol.vk(KeyEvent.KEYCODE_DEL))
        assertEquals(DeskProtocol.VK_DELETE, DeskProtocol.vk(KeyEvent.KEYCODE_FORWARD_DEL))
        assertEquals(DeskProtocol.VK_LEFT, DeskProtocol.vk(KeyEvent.KEYCODE_DPAD_LEFT))
        assertEquals(DeskProtocol.VK_LCONTROL, DeskProtocol.vk(KeyEvent.KEYCODE_CTRL_LEFT))
        assertEquals(0, DeskProtocol.vk(KeyEvent.KEYCODE_VOLUME_UP))
        assertEquals(0x43, DeskProtocol.vkForChar('c'))
        assertEquals(0, DeskProtocol.vkForChar('ä'))
    }

    private fun hex(s: String) = ByteArray(s.length / 2) { s.substring(2 * it, 2 * it + 2).toInt(16).toByte() }
}

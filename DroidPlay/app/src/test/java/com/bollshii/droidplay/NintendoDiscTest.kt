package com.bollshii.droidplay

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** GameCube/Wii detection from synthetic file headers (same fields Dolphin reads). */
class NintendoDiscTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private fun file(name: String, size: Int, fill: (ByteBuffer) -> Unit): File {
        val b = ByteBuffer.allocate(size).order(ByteOrder.BIG_ENDIAN)
        fill(b)
        return tmp.newFile(name).apply { writeBytes(b.array()) }
    }

    private fun system(f: File) = NintendoDisc.systemOf(f)

    private fun ByteBuffer.putAt(index: Int, bytes: ByteArray) = bytes.forEachIndexed { i, v -> put(index + i, v) }

    @Test
    fun isoHeaders() {
        assertEquals(GameSystem.GC, system(file("gc.iso", 0x440) { it.putInt(0x1C, 0xC2339F3D.toInt()) }))
        assertEquals(GameSystem.WII, system(file("wii.iso", 0x440) { it.putInt(0x18, 0x5D1C9EA3) }))
        assertEquals(GameSystem.GC, system(file("gc.gcm", 0x440) { it.putInt(0x1C, 0xC2339F3D.toInt()) }))
        // A PlayStation or PC .iso has neither magic: not a game for DroidPlay.
        assertNull(system(file("ps2.iso", 0x8800) { it.put(0x8001, 'C'.code.toByte()) }))
        assertNull(system(file("tiny.iso", 8) {}))
    }

    @Test
    fun compressedFormats() {
        fun wia(name: String, magic: String, type: Int) = file(name, 0x100) { b ->
            b.putAt(0, magic.toByteArray(Charsets.US_ASCII)); b.put(3, 1); b.putInt(0x48, type)
        }
        assertEquals(GameSystem.GC, system(wia("gc.rvz", "RVZ", 1)))
        assertEquals(GameSystem.WII, system(wia("wii.rvz", "RVZ", 2)))
        assertEquals(GameSystem.WII, system(wia("wii.wia", "WIA", 2)))
        assertNull(system(wia("broken.rvz", "XYZ", 1)))

        fun gcz(name: String, sub: Int) = file(name, 0x40) { b ->
            b.order(ByteOrder.LITTLE_ENDIAN).putInt(0, 0xB10BC001.toInt()).putInt(4, sub)
        }
        assertEquals(GameSystem.GC, system(gcz("gc.gcz", 0)))
        assertEquals(GameSystem.WII, system(gcz("wii.gcz", 1)))

        assertEquals(GameSystem.GC, system(file("gc.ciso", 0x8040) { b ->
            b.putAt(0, "CISO".toByteArray(Charsets.US_ASCII)); b.putInt(0x8000 + 0x1C, 0xC2339F3D.toInt())
        }))
        assertEquals(GameSystem.WII, system(file("game.wbfs", 0x20) {}))
        assertEquals(GameSystem.WII, system(file("channel.wad", 0x20) {}))
        assertEquals(GameSystem.GC, system(file("demo.tgc", 0x20) {}))
    }

    /** DOL with one text section at 0x100; [wii] puts "mtspr HID4, r3" into it. */
    private fun dol(name: String, wii: Boolean) = file(name, 0x200) { b ->
        b.putInt(0x00, 0x100) // text section 0: file offset
        b.putInt(0x48, 0x80003100.toInt()) // load address
        b.putInt(0x90, 0x100) // size
        b.putInt(0xE0, 0x80003100.toInt()) // entry point
        b.putInt(0x100, 0x60000000) // nop
        b.putInt(0x104, if (wii) 0x7C73FBA6 else 0x7C7FFBA6) // mtspr HID4 (1011), r3 – or HID2 (920 + …) for GameCube
    }

    @Test
    fun dolPrograms() {
        assertEquals(GameSystem.WII, system(dol("wii.dol", wii = true)))
        assertEquals(GameSystem.GC, system(dol("gc.dol", wii = false)))
        // Section beyond the end of the file: not a DOL.
        assertNull(system(file("bad.dol", 0x100) { b -> b.putInt(0x00, 0x100); b.putInt(0x90, 0x1000); b.putInt(0xE0, 0x80003100.toInt()) }))
        assertNull(system(file("text.dol", 0x100) { b -> b.putAt(0, "hello".toByteArray()) }))
    }

    /** 32-bit big-endian ELF with one executable segment at 0x100. */
    private fun elf(name: String, machine: Int, wii: Boolean) = file(name, 0x200) { b ->
        b.putAt(0, byteArrayOf(0x7F, 'E'.code.toByte(), 'L'.code.toByte(), 'F'.code.toByte(), 1, 2, 1))
        b.putShort(0x12, machine.toShort())
        b.putInt(0x1C, 0x34) // program headers
        b.putShort(0x2A, 32)
        b.putShort(0x2C, 1)
        b.putInt(0x34 + 4, 0x100) // p_offset
        b.putInt(0x34 + 16, 0x40) // p_filesz
        b.putInt(0x34 + 24, 5) // p_flags R+X
        b.putInt(0x110, if (wii) 0x7C13FBA6 else 0x60000000)
    }

    @Test
    fun elfPrograms() {
        assertEquals(GameSystem.WII, system(elf("wii.elf", 20, wii = true)))
        assertEquals(GameSystem.GC, system(elf("gc.elf", 20, wii = false)))
        // ARM (e.g. a 3DS homebrew ELF): not for Dolphin.
        assertNull(system(elf("arm.elf", 40, wii = false)))
    }

    @Test
    fun libraryUsesHeaders() {
        assertEquals(GameSystem.WII, Library.systemFor(file("game.iso", 0x440) { it.putInt(0x18, 0x5D1C9EA3) }))
        assertEquals(GameSystem.GBA, Library.systemFor(file("game.gba", 0x10) {}))
        assertNull(Library.systemFor(file("other.iso", 0x440) {}))
    }
}

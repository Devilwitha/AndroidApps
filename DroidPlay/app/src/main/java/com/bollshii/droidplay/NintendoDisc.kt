package com.bollshii.droidplay

import java.io.File
import java.io.RandomAccessFile

/**
 * Tells GameCube and Wii games apart by their file's header (both use .iso, .rvz, .dol …), the way Dolphin does.
 * Files that are neither (e.g. a PlayStation .iso) give null and are not listed.
 */
object NintendoDisc {
    val GC_EXTENSIONS = setOf("iso", "gcm", "ciso", "gcz", "rvz", "wia", "tgc", "dol", "elf")
    val WII_EXTENSIONS = setOf("iso", "gcm", "gcz", "rvz", "wia", "wbfs", "wad", "dol", "elf")
    val EXTENSIONS = GC_EXTENSIONS + WII_EXTENSIONS

    private const val WII_MAGIC = 0x5D1C9EA3L // disc header offset 0x18
    private const val GC_MAGIC = 0xC2339F3DL // disc header offset 0x1C
    private const val GCZ_MAGIC = 0xB10BC001L // little endian
    // mtspr HID4, rX – only Wii code touches HID4 (Dolphin's DolReader/ElfReader use the same test).
    private const val HID4_PATTERN = 0x7C13FBA6L
    private const val HID4_MASK = 0xFC1FFFFFL
    private const val MAX_CODE_SCAN = 64L shl 20

    fun systemOf(file: File): GameSystem? = try {
        RandomAccessFile(file, "r").use { f ->
            when (file.extension.lowercase()) {
                "wbfs", "wad" -> GameSystem.WII
                "tgc" -> GameSystem.GC
                "iso", "gcm" -> discAt(f, 0)
                // RVZ/WIA: file head (0x48 bytes), then the disc struct: disc type 1 = GameCube, 2 = Wii.
                "rvz", "wia" -> {
                    val magic = String(read(f, 0, 3), Charsets.US_ASCII)
                    if (magic != "RVZ" && magic != "WIA") null
                    else when (u32be(read(f, 0x48, 4), 0)) { 1L -> GameSystem.GC; 2L -> GameSystem.WII; else -> null }
                }
                // GCZ: magic, then sub type 0 = GameCube, 1 = Wii (little endian).
                "gcz" -> {
                    val h = read(f, 0, 8)
                    if (u32le(h, 0) != GCZ_MAGIC) null else if (u32le(h, 4) == 1L) GameSystem.WII else GameSystem.GC
                }
                // CISO: 0x8000 bytes block map, then the disc (CISO is used for GameCube games).
                "ciso" -> if (String(read(f, 0, 4), Charsets.US_ASCII) != "CISO") null else discAt(f, 0x8000) ?: GameSystem.GC
                "dol" -> dol(f)
                "elf" -> elf(f)
                else -> null
            }
        }
    } catch (_: Exception) {
        null
    }

    private fun discAt(f: RandomAccessFile, base: Long): GameSystem? {
        if (f.length() < base + 0x20) return null
        val h = read(f, base + 0x18, 8)
        return when {
            u32be(h, 0) == WII_MAGIC -> GameSystem.WII
            u32be(h, 4) == GC_MAGIC -> GameSystem.GC
            else -> null
        }
    }

    /** DOL: 7 text sections (offsets at 0x00, sizes at 0x90); Wii if the code uses HID4. */
    private fun dol(f: RandomAccessFile): GameSystem? {
        val len = f.length()
        if (len < 0x100) return null
        val h = read(f, 0, 0x100)
        val entry = u32be(h, 0xE0)
        if (entry and 0xF0000000L != 0x80000000L) return null
        var any = false
        for (i in 0 until 7) {
            val off = u32be(h, i * 4)
            val size = u32be(h, 0x90 + i * 4)
            if (size == 0L) continue
            if (off < 0x100 || off + size > len) return null
            any = true
            if (hasHid4(f, off, size)) return GameSystem.WII
        }
        return if (any) GameSystem.GC else null
    }

    /** ELF: only 32-bit big-endian PowerPC programs; Wii if an executable segment uses HID4. */
    private fun elf(f: RandomAccessFile): GameSystem? {
        val h = read(f, 0, 0x34)
        if (h[0] != 0x7F.toByte() || h[1] != 'E'.code.toByte() || h[2] != 'L'.code.toByte() || h[3] != 'F'.code.toByte()) return null
        if (h[4].toInt() != 1 || h[5].toInt() != 2) return null // 32 bit, big endian
        if (u16be(h, 0x12) != 20) return null // EM_PPC
        val phoff = u32be(h, 0x1C)
        val phentsize = u16be(h, 0x2A)
        val phnum = u16be(h, 0x2C)
        if (phentsize < 32 || phnum == 0) return null
        for (i in 0 until phnum) {
            val p = read(f, phoff + i.toLong() * phentsize, 32)
            val offset = u32be(p, 4)
            val filesz = u32be(p, 16)
            val flags = u32be(p, 24)
            if (flags and 1L != 0L && filesz > 0 && hasHid4(f, offset, filesz)) return GameSystem.WII
        }
        return GameSystem.GC
    }

    private fun hasHid4(f: RandomAccessFile, offset: Long, size: Long): Boolean {
        val n = minOf(size, MAX_CODE_SCAN, f.length() - offset).toInt() and 3.inv()
        if (n <= 0) return false
        val buf = ByteArray(minOf(n, 1 shl 20))
        var pos = 0
        f.seek(offset)
        while (pos < n) {
            val chunk = minOf(buf.size, n - pos)
            f.readFully(buf, 0, chunk)
            var i = 0
            while (i + 4 <= chunk) {
                if (u32be(buf, i) and HID4_MASK == HID4_PATTERN) return true
                i += 4
            }
            pos += chunk
        }
        return false
    }

    private fun read(f: RandomAccessFile, offset: Long, n: Int): ByteArray {
        val b = ByteArray(n)
        f.seek(offset)
        f.readFully(b)
        return b
    }

    private fun u32be(b: ByteArray, i: Int): Long =
        ((b[i].toLong() and 0xFF) shl 24) or ((b[i + 1].toLong() and 0xFF) shl 16) or ((b[i + 2].toLong() and 0xFF) shl 8) or (b[i + 3].toLong() and 0xFF)

    private fun u32le(b: ByteArray, i: Int): Long =
        (b[i].toLong() and 0xFF) or ((b[i + 1].toLong() and 0xFF) shl 8) or ((b[i + 2].toLong() and 0xFF) shl 16) or ((b[i + 3].toLong() and 0xFF) shl 24)

    private fun u16be(b: ByteArray, i: Int): Int = ((b[i].toInt() and 0xFF) shl 8) or (b[i + 1].toInt() and 0xFF)
}

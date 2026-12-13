package com.bollshii.droidplay

import android.content.Context
import android.os.Build
import android.os.Environment
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.zip.ZipFile
import java.util.zip.ZipInputStream

/** Folders in the internal storage, visible to the user (backups, BIOS files). */
object Dirs {
    val storage: File get() = Environment.getExternalStorageDirectory()
    val root: File get() = File(storage, "DroidPlay")

    /** Optional BIOS/firmware files (libretro system directory). */
    val system: File get() = File(root, "system").apply { mkdirs() }

    fun saves(system: GameSystem): File = File(root, "saves/${system.short}").apply { mkdirs() }

    fun states(system: GameSystem): File = File(root, "states/${system.short}").apply { mkdirs() }

    val defaultRoms: File get() = File(storage, "ROMs")
}

/** Downloads and stores the libretro cores (app-private folder; loaded with dlopen by LibretroDroid). */
object CoreStore {
    private const val BASE = "https://buildbot.libretro.com/nightly/android/latest"
    private const val ASSETS = "https://buildbot.libretro.com/assets/system"

    /** ABI of this process: the cores must match it. */
    val abi: String by lazy {
        when (System.getProperty("os.arch")) {
            "aarch64" -> "arm64-v8a"
            "x86_64" -> "x86_64"
            else -> Build.SUPPORTED_ABIS.firstOrNull() ?: "arm64-v8a"
        }
    }

    fun available(core: Core) = abi in core.abis

    private fun dir(ctx: Context) = File(ctx.filesDir, "cores").apply { mkdirs() }

    fun file(ctx: Context, core: Core) = File(dir(ctx), "${core.id}_libretro_android.so")

    fun installed(ctx: Context, core: Core) = file(ctx, core).isFile

    /** Written after the core's system files were unpacked completely. */
    private fun filesStamp(core: Core) = File(Dirs.system, ".${core.id}-systemdateien")

    /** The core's extra files (e.g. Dolphin's Sys folder) are there, or it needs none. */
    fun systemFilesReady(core: Core) = core.systemFiles == null || filesStamp(core).isFile

    /** Core and its system files are ready to play. */
    fun ready(ctx: Context, core: Core) = installed(ctx, core) && systemFilesReady(core)

    fun sizeMb(ctx: Context, core: Core): String = formatSize(file(ctx, core).length())

    /** Downloads [core] (zip from the libretro buildbot) and unpacks it, then its system files. [progress] gets 0..1. */
    suspend fun download(ctx: Context, core: Core, progress: (Float) -> Unit) {
        val share = if (core.systemFiles != null) 0.65f else 1f
        downloadCore(ctx, core) { p -> progress(p * share) }
        if (core.systemFiles != null) downloadSystemFiles(core) { p -> progress(share + p * (1f - share)) }
    }

    private suspend fun downloadCore(ctx: Context, core: Core, progress: (Float) -> Unit) = withContext(Dispatchers.IO) {
        if (!available(core)) throw IOException("${core.name} gibt es nicht für dieses Gerät ($abi).")
        val conn = URL("$BASE/$abi/${core.remoteName}.so.zip").openConnection() as HttpURLConnection
        conn.connectTimeout = 20_000
        conn.readTimeout = 60_000
        try {
            if (conn.responseCode != 200) throw IOException("Download von ${core.name} fehlgeschlagen (HTTP ${conn.responseCode}).")
            val total = conn.contentLengthLong.coerceAtLeast(1)
            val tmp = File(dir(ctx), "${core.id}.part")
            var read = 0L
            val counting = object : FilterInputStream(conn.inputStream) {
                override fun read(b: ByteArray, off: Int, len: Int): Int =
                    super.read(b, off, len).also { if (it > 0) { read += it; progress((read.toFloat() / total).coerceAtMost(1f)) } }
            }
            ZipInputStream(counting.buffered()).use { zip ->
                var entry = zip.nextEntry
                while (entry != null && !entry.name.endsWith(".so")) entry = zip.nextEntry
                if (entry == null) throw IOException("Im Download von ${core.name} ist kein Kern.")
                tmp.outputStream().use { zip.copyTo(it) }
            }
            if (!isElf(tmp)) {
                tmp.delete()
                throw IOException("Der Download von ${core.name} ist beschädigt.")
            }
            val target = file(ctx, core)
            target.setWritable(true)
            target.delete()
            if (!tmp.renameTo(target)) throw IOException("Kern konnte nicht gespeichert werden.")
            // Loaded code must not be writable (Android 14+ rules for dynamically loaded code).
            target.setReadOnly()
        } finally {
            conn.disconnect()
        }
    }

    /**
     * Downloads the core's system files (zip from the buildbot's assets) and unpacks them into the system folder,
     * e.g. Dolphin.zip -> system/dolphin-emu/Sys. [progress] gets 0..1.
     */
    suspend fun downloadSystemFiles(core: Core, progress: (Float) -> Unit) = withContext(Dispatchers.IO) {
        val files = core.systemFiles ?: return@withContext
        val root = Dirs.system.canonicalFile
        val stamp = filesStamp(core)
        stamp.delete()
        val conn = URL("$ASSETS/${files.zipName}").openConnection() as HttpURLConnection
        conn.connectTimeout = 20_000
        conn.readTimeout = 60_000
        try {
            if (conn.responseCode != 200) throw IOException("Download der ${files.label} fehlgeschlagen (HTTP ${conn.responseCode}).")
            val total = conn.contentLengthLong.coerceAtLeast(1)
            var read = 0L
            val counting = object : FilterInputStream(conn.inputStream) {
                override fun read(b: ByteArray, off: Int, len: Int): Int =
                    super.read(b, off, len).also { if (it > 0) { read += it; progress((read.toFloat() / total).coerceAtMost(1f)) } }
            }
            var count = 0
            ZipInputStream(counting.buffered()).use { zip ->
                var entry = zip.nextEntry
                while (entry != null) {
                    val target = File(root, entry.name).canonicalFile
                    // Only below the system folder (no "../" paths from the archive).
                    if (!target.path.startsWith(root.path + File.separator)) throw IOException("Ungültiger Pfad in ${files.zipName}: ${entry.name}")
                    if (entry.isDirectory) target.mkdirs()
                    else {
                        target.parentFile?.mkdirs()
                        target.outputStream().use { zip.copyTo(it) }
                        count++
                    }
                    entry = zip.nextEntry
                }
            }
            if (count == 0) throw IOException("In ${files.zipName} sind keine Dateien.")
            stamp.writeText("$count Dateien aus ${files.zipName}")
        } finally {
            conn.disconnect()
        }
    }

    fun delete(ctx: Context, core: Core) {
        file(ctx, core).apply { setWritable(true); delete() }
        // The system files stay (they are in the user's folder) but are fetched again with the core.
        filesStamp(core).delete()
    }

    private fun isElf(f: File): Boolean = f.inputStream().use { s ->
        val b = ByteArray(4)
        s.read(b) == 4 && b[0] == 0x7f.toByte() && b[1] == 'E'.code.toByte() && b[2] == 'L'.code.toByte() && b[3] == 'F'.code.toByte()
    }
}

fun formatSize(bytes: Long): String = when {
    bytes >= 1L shl 30 -> "%.1f GB".format(bytes / 1073741824.0)
    bytes >= 1L shl 20 -> "%.1f MB".format(bytes / 1048576.0)
    else -> "${(bytes + 1023) / 1024} KB"
}

/** A game file of the user. */
class Game(val file: File, val system: GameSystem) {
    val name: String = file.nameWithoutExtension
    val path: String get() = file.absolutePath
}

object Library {
    /** System of a game file; for .zip the first game inside decides (not for 3DS, GameCube and Wii games). */
    fun systemFor(file: File): GameSystem? {
        val ext = file.extension.lowercase()
        // GameCube and Wii share file types: the header decides (and other .iso files are left out).
        if (ext in NintendoDisc.EXTENSIONS) return NintendoDisc.systemOf(file)
        if (ext != "zip") return GameSystem.forExtension(ext)
        return try {
            ZipFile(file).use { zip ->
                zip.entries().asSequence().mapNotNull { GameSystem.forExtension(it.name.substringAfterLast('.', "")) }
                    .firstOrNull { it.zipAllowed }
            }
        } catch (_: Exception) {
            null
        }
    }

    /** All games below [root] (up to 5 folders deep, hidden folders and DroidPlay's own folder left out). */
    suspend fun scan(root: File): List<Game> = withContext(Dispatchers.IO) {
        if (!root.isDirectory) return@withContext emptyList()
        root.walkTopDown()
            .maxDepth(5)
            .onEnter { it == root || (!it.name.startsWith(".") && it.absolutePath != Dirs.root.absolutePath) }
            .filter { it.isFile }
            .mapNotNull { f -> systemFor(f)?.let { Game(f, it) } }
            .sortedBy { it.name.lowercase() }
            .toList()
    }

    /**
     * The file the core loads: zipped games are unpacked to the cache (cores load games by path).
     * Throws IOException with a readable message.
     */
    fun prepare(ctx: Context, file: File): File {
        if (file.extension.lowercase() != "zip") return file
        val dir = File(ctx.cacheDir, "rom").apply { deleteRecursively(); mkdirs() }
        ZipFile(file).use { zip ->
            val entry = zip.entries().asSequence().firstOrNull { e ->
                !e.isDirectory && GameSystem.forExtension(e.name.substringAfterLast('.', ""))?.zipAllowed == true
            } ?: throw IOException("Im Archiv ist kein unterstütztes Spiel.")
            val out = File(dir, File(entry.name).name)
            zip.getInputStream(entry).use { input -> out.outputStream().use { input.copyTo(it) } }
            return out
        }
    }
}

/** App settings (private SharedPreferences). */
class PlaySettings(ctx: Context) {
    private val prefs = ctx.getSharedPreferences("settings", Context.MODE_PRIVATE)

    var romFolder: String
        get() = prefs.getString("rom_folder", null) ?: Dirs.defaultRoms.absolutePath
        set(v) = prefs.edit().putString("rom_folder", v).apply()

    /** Chosen core of [system]; the first one available for this device otherwise. */
    fun coreFor(system: GameSystem): Core {
        val chosen = prefs.getString("core_${system.name}", null)
        return system.cores.firstOrNull { it.id == chosen && CoreStore.available(it) }
            ?: system.cores.firstOrNull { CoreStore.available(it) }
            ?: system.cores.first()
    }

    fun setCore(system: GameSystem, core: Core) = prefs.edit().putString("core_${system.name}", core.id).apply()

    /** How the Wii Remote is played (Dolphin's Wii device and the on-screen controls). */
    var wiiController: WiiController
        get() = WiiController.entries.firstOrNull { it.name == prefs.getString("wii_controller", null) } ?: WiiController.NUNCHUK
        set(v) = prefs.edit().putString("wii_controller", v.name).apply()

    /** On-screen controls for [system] (Wii: depends on the chosen Wii controller). */
    fun padFor(system: GameSystem): Pad = if (system == GameSystem.WII) wiiController.pad else system.pad

    var padOpacity: Float
        get() = prefs.getFloat("pad_opacity", 0.6f)
        set(v) = prefs.edit().putFloat("pad_opacity", v).apply()

    var padScale: Float
        get() = prefs.getFloat("pad_scale", 1f)
        set(v) = prefs.edit().putFloat("pad_scale", v).apply()

    var haptics: Boolean
        get() = prefs.getBoolean("haptics", true)
        set(v) = prefs.edit().putBoolean("haptics", v).apply()

    /** Save the game state when leaving and continue there at the next start. */
    var autoResume: Boolean
        get() = prefs.getBoolean("auto_resume", true)
        set(v) = prefs.edit().putBoolean("auto_resume", v).apply()

    var recent: List<String>
        get() = prefs.getString("recent", "")!!.split('\n').filter { it.isNotBlank() }
        set(v) = prefs.edit().putString("recent", v.take(12).joinToString("\n")).apply()

    fun addRecent(path: String) {
        recent = listOf(path) + recent.filter { it != path }
    }
}

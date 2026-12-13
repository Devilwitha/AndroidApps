package com.bollshii.droidplay

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FilterInputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import org.json.JSONObject

/**
 * Standalone emulator apps DroidPlay hands games to. GameCube and Wii run in the official Dolphin app: DroidPlay's
 * own frontend (LibretroDroid 0.14) cannot keep Dolphin's OpenGL state apart from its own yet.
 */
enum class ExternalApp(val label: String, val pkg: String, val activity: String, val website: String) {
    DOLPHIN("Dolphin", "org.dolphinemu.dolphinemu", "org.dolphinemu.dolphinemu.ui.main.MainActivity", "https://dolphin-emu.org/download/");

    /** Installed version, or null if the app is missing. */
    fun installedVersion(ctx: Context): String? = try {
        ctx.packageManager.getPackageInfo(pkg, 0).versionName ?: "?"
    } catch (_: PackageManager.NameNotFoundException) {
        null
    }

    /**
     * Starts [game] in this app. Dolphin takes a content URI (scoped storage) or, in older versions, a raw path
     * ("AutoStartFile") and starts the game right away (Dolphin's StartupHandler). False if the app is missing.
     */
    fun launch(ctx: Context, game: Game): Boolean {
        if (installedVersion(ctx) == null) return false
        val uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.files", game.file)
        val intent = Intent(Intent.ACTION_VIEW)
            .setClassName(pkg, activity)
            .setDataAndType(uri, "application/octet-stream")
            .putExtra("AutoStartFile", game.path)
            // A fresh Dolphin task: an open Dolphin would otherwise only come to the front, without the new game.
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
        return try {
            ctx.startActivity(intent)
            true
        } catch (_: ActivityNotFoundException) {
            false
        } catch (_: SecurityException) {
            false
        }
    }

    fun openStore(ctx: Context) {
        try {
            ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=$pkg")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (_: ActivityNotFoundException) {
            ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(website)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
    }
}

/** The latest Dolphin release from dolphin-emu.org (the official APK, as in the Play Store). */
object DolphinDownload {
    /** Dolphin's own update service: newest release ("beta" track) with one download per platform. */
    private const val LATEST = "https://dolphin-emu.org/update/latest/beta"

    class Release(val version: String, val url: String)

    /** Newest release and its Android APK (versions like 2609, 2609a, 2609b). */
    suspend fun latest(): Release = withContext(Dispatchers.IO) {
        val json = JSONObject(open(LATEST).use { c -> c.inputStream.bufferedReader().readText() })
        val artifacts = json.getJSONArray("artifacts")
        val apk = (0 until artifacts.length()).map { artifacts.getJSONObject(it) }
            .firstOrNull { it.optString("system") == "Android" || it.optString("url").endsWith(".apk") }
            ?: throw IOException("Dolphin ${json.optString("shortrev")} hat keine Android-APK.")
        Release(json.getString("shortrev"), apk.getString("url"))
    }

    /** Downloads [r] to the cache; [progress] gets 0..1. */
    suspend fun download(ctx: Context, r: Release, progress: (Float) -> Unit): File = withContext(Dispatchers.IO) {
        val dir = File(ctx.cacheDir, "apk").apply { mkdirs() }
        val target = File(dir, "dolphin-${r.version}.apk")
        val tmp = File(dir, "dolphin.part")
        open(r.url).use { c ->
            val total = c.contentLengthLong.coerceAtLeast(1)
            var read = 0L
            val input = object : FilterInputStream(c.inputStream) {
                override fun read(b: ByteArray, off: Int, len: Int): Int =
                    super.read(b, off, len).also { if (it > 0) { read += it; progress((read.toFloat() / total).coerceAtMost(1f)) } }
            }
            tmp.outputStream().use { input.copyTo(it) }
        }
        target.delete()
        if (!tmp.renameTo(target)) throw IOException("Die Dolphin-APK konnte nicht gespeichert werden.")
        target
    }

    /** Hands the APK to Android's installer (asks the user; DroidPlay may install apps, as for its own updates). */
    fun install(ctx: Context, apk: File) {
        val uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.files", apk)
        ctx.startActivity(
            Intent(Intent.ACTION_VIEW).setDataAndType(uri, "application/vnd.android.package-archive")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        )
    }

    private class Conn(val conn: HttpURLConnection) : AutoCloseable {
        val inputStream get() = conn.inputStream
        val contentLengthLong get() = conn.contentLengthLong
        override fun close() = conn.disconnect()
    }

    private fun open(url: String): Conn {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 20_000
        c.readTimeout = 60_000
        c.setRequestProperty("User-Agent", "DroidPlay")
        if (c.responseCode != 200) {
            c.disconnect()
            throw IOException("dolphin-emu.org antwortet nicht (HTTP ${c.responseCode}).")
        }
        return Conn(c)
    }
}

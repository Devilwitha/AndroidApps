package com.bollshii.update

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.Build
import androidx.core.content.pm.PackageInfoCompat
import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/**
 * Updates the app from the GitHub releases of the repo. Releases are tagged "<prefix>-v1.0.<build>",
 * where <build> is the app's versionCode (the CI run number), and carry the APK as an asset.
 * Shared by all apps of the repo (source folder Shared/updater).
 */
class Updater(context: Context, private val tagPrefix: String, private val apkName: String) {
    companion object {
        const val REPO = "Devilwitha/AndroidApps"
        private const val API = "https://api.github.com/repos/$REPO"

        /** Messages from the package installer (see [UpdateReceiver]). */
        val installStatus = MutableStateFlow<String?>(null)
    }

    data class Release(val build: Int, val name: String, val notes: String, val assetUrl: String, val size: Long)

    private val ctx = context.applicationContext
    private val prefs = ctx.getSharedPreferences("updater", Context.MODE_PRIVATE)

    /** Token built into the app by CI (GitHub secret UPDATE_TOKEN); empty in local builds. */
    private val builtInToken: String = try {
        val id = context.resources.getIdentifier("update_token_enc", "string", context.packageName)
        if (id == 0) "" else String(android.util.Base64.decode(context.getString(id), android.util.Base64.DEFAULT)).reversed().trim()
    } catch (_: Exception) {
        ""
    }

    val hasBuiltInToken: Boolean get() = builtInToken.isNotBlank()

    /** The user's own token wins over the built-in one. */
    private val effectiveToken: String get() = token.ifBlank { builtInToken }

    /** Own read-only GitHub token – only needed while the repo is private and no token is built in. */
    var token: String
        get() = prefs.getString("token", "") ?: ""
        set(v) = prefs.edit().putString("token", v.trim()).apply()

    var autoCheck: Boolean
        get() = prefs.getBoolean("auto_check", true)
        set(v) = prefs.edit().putBoolean("auto_check", v).apply()

    private val info get() = ctx.packageManager.getPackageInfo(ctx.packageName, 0)
    val installedBuild: Int get() = PackageInfoCompat.getLongVersionCode(info).toInt()
    val installedName: String get() = info.versionName ?: "?"

    fun isNewer(r: Release?) = r != null && r.build > installedBuild

    /** The newest release of this app, or null if there is none. Throws IOException with a readable message. */
    fun latest(): Release? {
        // GitHub's release list can lag behind by hours; the tags are always current. So: newest tags
        // first, then fetch exactly that release.
        val refs = JSONArray(read("$API/git/matching-refs/tags/$tagPrefix-v"))
        val tags = (0 until refs.length()).mapNotNull { i ->
            val tag = refs.getJSONObject(i).optString("ref").removePrefix("refs/tags/")
            if (!tag.startsWith("$tagPrefix-v")) null else tag.substringAfterLast('.').toIntOrNull()?.let { it to tag }
        }.sortedByDescending { it.first }
        var lastError: IOException? = null
        for ((build, tag) in tags.take(8)) {
            val r = try {
                JSONObject(read("$API/releases/tags/$tag"))
            } catch (e: IOException) {
                lastError = e // tag without release (build still running or failed)
                continue
            }
            if (r.optBoolean("draft")) continue
            val assets = r.getJSONArray("assets")
            val asset = (0 until assets.length()).map { assets.getJSONObject(it) }
                .firstOrNull { it.optString("name") == apkName } ?: continue
            return Release(build, r.optString("name", tag), r.optString("body", ""), asset.getString("url"), asset.optLong("size"))
        }
        if (lastError != null && lastError.message.orEmpty().contains("Token")) throw lastError
        return null
    }

    private fun read(url: String): String = request(url).use { it.inputStream.bufferedReader().readText() }

    /** Downloads the APK of [r] into the cache. [onProgress] gets 0..1. */
    fun download(r: Release, onProgress: (Float) -> Unit): File {
        val dir = File(ctx.cacheDir, "update").apply { mkdirs() }
        dir.listFiles()?.forEach { it.delete() }
        val file = File(dir, apkName)
        request(r.assetUrl, accept = "application/octet-stream").use { conn ->
            val total = conn.contentLengthLong.takeIf { it > 0 } ?: r.size
            conn.inputStream.use { input ->
                file.outputStream().use { out ->
                    val buf = ByteArray(64 * 1024)
                    var done = 0L
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        done += n
                        if (total > 0) onProgress((done.toFloat() / total).coerceAtMost(1f))
                    }
                }
            }
        }
        return file
    }

    /** Whether Android lets this app install APKs ("Install unknown apps"). */
    fun canInstall(): Boolean = ctx.packageManager.canRequestPackageInstalls()

    /**
     * Hands the APK to the package installer. Android asks the user to confirm (the first time);
     * once this app installed itself, later updates go through without asking (Android 12+).
     */
    fun install(file: File) {
        val installer = ctx.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
            setAppPackageName(ctx.packageName)
            if (Build.VERSION.SDK_INT >= 31) setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
        }
        val id = installer.createSession(params)
        installer.openSession(id).use { session ->
            session.openWrite("update.apk", 0, file.length()).use { out ->
                file.inputStream().use { it.copyTo(out) }
                session.fsync(out)
            }
            val flags = PendingIntent.FLAG_UPDATE_CURRENT or (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0)
            val pi = PendingIntent.getBroadcast(ctx, id, Intent(ctx, UpdateReceiver::class.java).setPackage(ctx.packageName), flags)
            installStatus.value = "Installiere …"
            session.commit(pi.intentSender)
        }
    }

    /** GET with redirects; the token is only sent to api.github.com (not to the download host). */
    private fun request(start: String, accept: String = "application/vnd.github+json"): AutoCloseableConnection {
        var url = URL(start)
        repeat(6) {
            val conn = url.openConnection() as HttpURLConnection
            conn.instanceFollowRedirects = false
            conn.connectTimeout = 15_000
            conn.readTimeout = 30_000
            conn.setRequestProperty("Accept", accept)
            conn.setRequestProperty("User-Agent", "AndroidApps-Updater")
            conn.setRequestProperty("X-GitHub-Api-Version", "2022-11-28")
            if (url.host == "api.github.com" && effectiveToken.isNotBlank()) conn.setRequestProperty("Authorization", "Bearer $effectiveToken")
            val code = try {
                conn.responseCode
            } catch (e: IOException) {
                throw IOException("Keine Verbindung zu GitHub (${e.message}).")
            }
            when {
                code in 300..399 -> {
                    val loc = conn.getHeaderField("Location") ?: throw IOException("GitHub: Weiterleitung ohne Ziel.")
                    conn.disconnect()
                    url = URL(url, loc)
                }
                code in 200..299 -> return AutoCloseableConnection(conn)
                else -> {
                    conn.disconnect()
                    throw IOException(
                        when {
                            code == 404 && effectiveToken.isBlank() -> "Das Repo ist privat: unten einen GitHub-Token eintragen (oder das Repo öffentlich machen)."
                            code == 404 -> "Der Token hat keinen Zugriff auf $REPO (Berechtigung „Contents: Read“ nötig)."
                            code == 401 -> "GitHub-Token ungültig oder abgelaufen."
                            code == 403 || code == 429 -> "GitHub-Limit erreicht – bitte später erneut versuchen."
                            else -> "GitHub antwortet mit Fehler $code."
                        }
                    )
                }
            }
        }
        throw IOException("GitHub: zu viele Weiterleitungen.")
    }

    class AutoCloseableConnection(private val conn: HttpURLConnection) : AutoCloseable {
        val inputStream get() = conn.inputStream
        val contentLengthLong get() = conn.contentLengthLong
        override fun close() = conn.disconnect()
    }
}

/** Result of the installation; asks the user to confirm when Android requires it. */
class UpdateReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                @Suppress("DEPRECATION")
                val confirm = intent.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)
                if (confirm != null) {
                    Updater.installStatus.value = "Bitte die Installation bestätigen."
                    try {
                        context.startActivity(confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    } catch (e: Exception) {
                        Updater.installStatus.value = "Bestätigungsdialog ließ sich nicht öffnen: ${e.message}"
                    }
                }
            }
            PackageInstaller.STATUS_SUCCESS -> Updater.installStatus.value = "Aktualisiert – die App startet neu."
            PackageInstaller.STATUS_FAILURE_ABORTED, PackageInstaller.STATUS_FAILURE_BLOCKED -> Updater.installStatus.value =
                "Installation abgebrochen" + (intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)?.let { " ($it)" } ?: "") + ". " +
                    "Im Android-Dialog „Aktualisieren“ tippen. Blockiert Play Protect: „Weitere Details“ → „Trotzdem installieren“. " +
                    "Fragt Android nach „Unbekannte Apps installieren“: für diese App erlauben. Alternativ am PC mit DroidSetup „Nach Updates suchen“."
            PackageInstaller.STATUS_FAILURE_CONFLICT, PackageInstaller.STATUS_FAILURE_INCOMPATIBLE ->
                Updater.installStatus.value = "Installation fehlgeschlagen: anders signierte Version installiert. Einmal deinstallieren und das Release neu installieren."
            else -> Updater.installStatus.value =
                "Installation fehlgeschlagen: " + (intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE) ?: "unbekannter Fehler")
        }
    }
}

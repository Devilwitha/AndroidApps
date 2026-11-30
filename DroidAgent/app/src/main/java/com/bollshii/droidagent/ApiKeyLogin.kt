package com.bollshii.droidagent

import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import androidx.browser.customtabs.CustomTabsIntent
import com.anthropic.client.okhttp.AnthropicOkHttpClient
import com.anthropic.errors.AnthropicServiceException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * "Sign in like on the website": opens the API-key page of the Claude Platform in an in-app browser tab.
 * The user signs in there (Google, email, …), creates a key and copies it; when they come back,
 * [takeKeyFromClipboard] picks the key up from the clipboard.
 */
object ApiKeyLogin {
    const val KEYS_URL = "https://platform.claude.com/settings/keys"

    private val KEY_REGEX = Regex("sk-ant-[A-Za-z0-9_\\-]{20,}")

    /** Set while the login tab is open, so the app knows to look at the clipboard when it returns. */
    @Volatile
    var awaitingKey = false

    fun open(ctx: Context) {
        awaitingKey = true
        try {
            CustomTabsIntent.Builder().setShowTitle(true).build().launchUrl(ctx, Uri.parse(KEYS_URL))
        } catch (_: Exception) {
            ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(KEYS_URL)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
    }

    /**
     * Returns an API key found on the clipboard and clears the clipboard afterwards.
     * Must be called while the app window has focus (Android 10+ restricts clipboard reads otherwise).
     */
    fun takeKeyFromClipboard(ctx: Context): String? {
        val cb = ctx.getSystemService(ClipboardManager::class.java) ?: return null
        val clip = try {
            cb.primaryClip
        } catch (_: SecurityException) {
            null
        } ?: return null
        if (clip.itemCount == 0) return null
        val text = clip.getItemAt(0).coerceToText(ctx)?.toString() ?: return null
        val key = KEY_REGEX.find(text)?.value ?: return null
        try {
            if (Build.VERSION.SDK_INT >= 28) cb.clearPrimaryClip()
        } catch (_: Exception) {
        }
        awaitingKey = false
        return key
    }

    /** Checks a key with a free call (model list). Returns null if valid, otherwise an error message. */
    suspend fun validate(key: String): String? = withContext(Dispatchers.IO) {
        try {
            val client = AnthropicOkHttpClient.builder().apiKey(key).build()
            try {
                client.models().list()
            } finally {
                client.close()
            }
            null
        } catch (e: AnthropicServiceException) {
            if (e.statusCode() == 401) "Der API-Key ist ungültig." else "API-Fehler ${e.statusCode()}: ${e.message}"
        } catch (e: Exception) {
            "Prüfung fehlgeschlagen: ${e.message}"
        }
    }
}

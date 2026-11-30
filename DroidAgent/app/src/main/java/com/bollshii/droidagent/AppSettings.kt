package com.bollshii.droidagent

import android.content.Context
import android.os.Environment

/** Simple wrapper around the app's private SharedPreferences. */
class AppSettings(context: Context) {
    private val prefs = context.getSharedPreferences("settings", Context.MODE_PRIVATE)

    var apiKey: String
        get() = prefs.getString("api_key", "") ?: ""
        set(v) = prefs.edit().putString("api_key", v.trim()).apply()

    var model: String
        get() = prefs.getString("model", DEFAULT_MODEL) ?: DEFAULT_MODEL
        set(v) = prefs.edit().putString("model", v).apply()

    /** low | medium | high | xhigh | max */
    var effort: String
        get() = prefs.getString("effort", "high") ?: "high"
        set(v) = prefs.edit().putString("effort", v).apply()

    /** true = ask before every changing action, false = run everything automatically */
    var askBeforeChanges: Boolean
        get() = prefs.getBoolean("ask_before_changes", true)
        set(v) = prefs.edit().putBoolean("ask_before_changes", v).apply()

    var useRoot: Boolean
        get() = prefs.getBoolean("use_root", false)
        set(v) = prefs.edit().putBoolean("use_root", v).apply()

    /** Read answers aloud when the agent is used as voice assistant. */
    var voiceReply: Boolean
        get() = prefs.getBoolean("voice_reply", true)
        set(v) = prefs.edit().putBoolean("voice_reply", v).apply()

    var workDir: String
        get() = prefs.getString("work_dir", STORAGE_ROOT) ?: STORAGE_ROOT
        set(v) = prefs.edit().putString("work_dir", v).apply()

    companion object {
        const val DEFAULT_MODEL = "claude-opus-5-5"
        val STORAGE_ROOT: String = Environment.getExternalStorageDirectory().absolutePath

        val MODELS = listOf(
            "claude-opus-5-5" to "Claude Opus 5.5 (Standard)",
            "claude-sonnet-5-5" to "Claude Sonnet 5.5 (schneller, günstiger)",
            "claude-haiku-5-5" to "Claude Haiku 5.5 (am günstigsten)",
            "claude-fable-5-2" to "Claude Fable 5.2 (am stärksten, teuer)",
        )
        val EFFORTS = listOf("low", "medium", "high", "xhigh", "max")
    }
}

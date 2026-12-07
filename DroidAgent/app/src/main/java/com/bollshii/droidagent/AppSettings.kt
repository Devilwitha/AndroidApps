package com.bollshii.droidagent

import android.content.Context
import android.os.Environment
import com.bollshii.droidagent.agent.ClaudeCode

/** Simple wrapper around the app's private SharedPreferences. */
class AppSettings(context: Context) {
    private val prefs = context.getSharedPreferences("settings", Context.MODE_PRIVATE)

    var apiKey: String
        get() = prefs.getString("api_key", "") ?: ""
        set(v) = prefs.edit().putString("api_key", v.trim()).apply()

    /** How DroidAgent reaches Claude: [BACKEND_PLAN] (Claude Code with the Claude plan) or [BACKEND_API] (API key). */
    var backend: String
        get() = prefs.getString("backend", BACKEND_PLAN) ?: BACKEND_PLAN
        set(v) = prefs.edit().putString("backend", v).apply()

    /** Command in Termux that starts Claude Code. */
    var claudeCommand: String
        get() = prefs.getString("claude_command", null)?.takeIf { it.isNotBlank() } ?: ClaudeCode.DEFAULT_COMMAND
        set(v) = prefs.edit().putString("claude_command", v.trim()).apply()

    /** Claude Code answered or was found signed in the last time it was checked. */
    var claudeCodeReady: Boolean
        get() = prefs.getBoolean("claude_code_ready", false)
        set(v) = prefs.edit().putBoolean("claude_code_ready", v).apply()

    /** Remote Control was started and not ended: DroidAgent resumes its tools for it when opened. */
    var remoteActive: Boolean
        get() = prefs.getBoolean("remote_active", false)
        set(v) = prefs.edit().putBoolean("remote_active", v).apply()

    /** Port and secret of DroidAgent's tools for Remote Control (kept, so its sessions find them after a restart). */
    var remotePort: Int
        get() = prefs.getInt("remote_port", 0)
        set(v) = prefs.edit().putInt("remote_port", v).apply()

    var remoteToken: String
        get() = prefs.getString("remote_token", "") ?: ""
        set(v) = prefs.edit().putString("remote_token", v).apply()

    /** The chat that was open last: shown again when the app starts. */
    var lastChat: String
        get() = prefs.getString("last_chat", "") ?: ""
        set(v) = prefs.edit().putString("last_chat", v).apply()

    /** Set up enough to send requests. */
    fun ready(): Boolean = if (backend == BACKEND_API) apiKey.isNotBlank() else claudeCodeReady

    var model: String
        get() = prefs.getString("model", DEFAULT_MODEL) ?: DEFAULT_MODEL
        set(v) = prefs.edit().putString("model", v).apply()

    /** low | medium | high | xhigh | max */
    var effort: String
        get() = prefs.getString("effort", "high") ?: "high"
        set(v) = prefs.edit().putString("effort", v).apply()

    /**
     * true = ask before every changing action, false = automatic mode (default): run everything without asking.
     * New key so that existing installs switch to automatic mode once.
     */
    var askBeforeChanges: Boolean
        get() = prefs.getBoolean("ask_before_changes_v2", false)
        set(v) = prefs.edit().putBoolean("ask_before_changes_v2", v).apply()

    var useRoot: Boolean
        get() = prefs.getBoolean("use_root", false)
        set(v) = prefs.edit().putBoolean("use_root", v).apply()

    /** Answer spoken requests with speech (like Gemini), in the assistant panel and in the chat. */
    var voiceReply: Boolean
        get() = prefs.getBoolean("voice_reply", true)
        set(v) = prefs.edit().putBoolean("voice_reply", v).apply()

    /** After a spoken answer, listen again automatically (conversation mode). */
    var continueConversation: Boolean
        get() = prefs.getBoolean("voice_continue", true)
        set(v) = prefs.edit().putBoolean("voice_continue", v).apply()

    /** Text-to-speech rate, 1.0 = normal. */
    var speechRate: Float
        get() = prefs.getFloat("speech_rate", 1.0f)
        set(v) = prefs.edit().putFloat("speech_rate", v).apply()

    /** Listen for "Hey Bollshii" in the background. */
    var hotwordEnabled: Boolean
        get() = prefs.getBoolean("hotword", false)
        set(v) = prefs.edit().putBoolean("hotword", v).apply()

    /** Keep listening for the wake word while the screen is off (uses more battery). */
    var hotwordScreenOff: Boolean
        get() = prefs.getBoolean("hotword_screen_off", false)
        set(v) = prefs.edit().putBoolean("hotword_screen_off", v).apply()

    /** Restart the phone automatically every [autoRebootDays] days at [autoRebootHour] o'clock. */
    var autoRebootEnabled: Boolean
        get() = prefs.getBoolean("auto_reboot", false)
        set(v) = prefs.edit().putBoolean("auto_reboot", v).apply()

    var autoRebootDays: Int
        get() = prefs.getInt("auto_reboot_days", 3)
        set(v) = prefs.edit().putInt("auto_reboot_days", v).apply()

    var autoRebootHour: Int
        get() = prefs.getInt("auto_reboot_hour", 4)
        set(v) = prefs.edit().putInt("auto_reboot_hour", v).apply()

    /** Time (epoch ms) of the next scheduled restart, 0 = none. */
    var nextReboot: Long
        get() = prefs.getLong("next_reboot", 0L)
        set(v) = prefs.edit().putLong("next_reboot", v).apply()

    /** How often the pending restart was postponed because the phone was in use. */
    var rebootPostponed: Int
        get() = prefs.getInt("reboot_postponed", 0)
        set(v) = prefs.edit().putInt("reboot_postponed", v).apply()

    var workDir: String
        get() = prefs.getString("work_dir", STORAGE_ROOT) ?: STORAGE_ROOT
        set(v) = prefs.edit().putString("work_dir", v).apply()

    companion object {
        const val DEFAULT_MODEL = "claude-opus-5-5"
        const val BACKEND_PLAN = "plan"
        const val BACKEND_API = "api"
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

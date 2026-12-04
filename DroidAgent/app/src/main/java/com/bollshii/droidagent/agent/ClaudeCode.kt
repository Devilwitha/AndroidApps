package com.bollshii.droidagent.agent

import android.content.Context
import org.json.JSONObject

/**
 * Claude Code in Termux: installation, sign-in and status. Claude Code runs unmodified (Anthropic's official
 * installer) in Ubuntu via proot-distro and uses the user's Claude plan (Pro/Max) like on a PC.
 */
object ClaudeCode {
    /** Folder in Termux for the files DroidAgent hands to Claude Code (system prompt, MCP configuration). */
    const val TERMUX_DIR = "${Termux.HOME}/.droidagent"

    /** Starts claude; the folder is bound so Claude Code inside Ubuntu finds the files under the same path. */
    const val DEFAULT_COMMAND = "proot-distro login ubuntu --bind $TERMUX_DIR -- /root/.local/bin/claude"

    fun script(ctx: Context, name: String): String =
        ctx.assets.open("claude/$name").bufferedReader().use { it.readText() }.replace("\r", "")

    /** Opens Termux and installs proot-distro, Ubuntu and Claude Code, then signs in. */
    fun install(ctx: Context) =
        Termux.openSession(ctx, arrayOf("-c", script(ctx, "setup.sh"), "setup"), "Claude Code installieren")

    /** Opens Termux with the sign-in of Claude Code ([command] starts claude). */
    fun login(ctx: Context, command: String) =
        Termux.openSession(ctx, arrayOf("-c", script(ctx, "login.sh"), "login", command), "Claude Code anmelden")

    class Status(val signedIn: Boolean, val text: String)

    /** Checks whether Claude Code is installed and signed in with a Claude plan. */
    suspend fun status(ctx: Context, command: String): Status {
        val r = Termux.run(
            ctx,
            arrayOf(
                "-c",
                "mkdir -p \"\$HOME/.droidagent\"; eval \"\$1 --version\" 2>&1; echo @@STATUS@@; eval \"\$1 auth status\" 2>&1",
                "status", command,
            ),
            180,
        )
        if (r.timedOut || r.error != null) return Status(false, Termux.format(r, 180).trim())
        val out = r.stdout + r.stderr
        val version = out.substringBefore("@@STATUS@@").lines().map { it.trim() }
            .firstOrNull { it.contains("Claude Code") }
        val statusText = out.substringAfter("@@STATUS@@", "")
        val json = statusText.indexOf('{').takeIf { it >= 0 }?.let { start ->
            try {
                JSONObject(statusText.substring(start, statusText.lastIndexOf('}') + 1))
            } catch (_: Exception) {
                null
            }
        }
        if (version == null && json == null) {
            val missing = out.contains("not found", true) || out.contains("No such file", true) ||
                out.contains("not installed", true) || out.contains("nicht installiert", true)
            return Status(
                false,
                if (missing) "Claude Code ist noch nicht installiert. „Claude Code installieren“ antippen."
                else "Claude Code antwortet nicht wie erwartet:\n" + out.trim().take(1500),
            )
        }
        val v = version?.let { "$it\n" } ?: ""
        if (json == null) return Status(false, v + "Anmeldestatus unbekannt:\n" + statusText.trim().take(1000))
        if (!json.optBoolean("loggedIn", false)) return Status(false, v + "Installiert, aber nicht angemeldet. „Anmelden“ antippen.")
        val method = json.optString("authMethod")
        val plan = json.optString("subscriptionType").ifEmpty { json.optString("planTier") }
        return if (method == "claude.ai") Status(true, v + "Angemeldet mit deinem Claude-Abo" + (if (plan.isNotEmpty()) " ($plan)" else "") + " ✓")
        else Status(true, v + "Angemeldet, aber nicht mit einem Claude-Abo ($method) – die Nutzung wird dann über die API abgerechnet.")
    }
}

package com.bollshii.droidagent.agent

import android.content.Context
import android.os.Build
import com.bollshii.droidagent.AppSettings
import org.json.JSONArray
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

    // ---------- shared by the chat (stream-json) and Remote Control ----------

    /** DroidAgent's tools as MCP tool objects (name, description, inputSchema). */
    fun toolSchemas(tools: AgentTools): JSONArray = JSONArray().apply {
        tools.defs.forEach { d ->
            put(
                JSONObject()
                    .put("name", d.name)
                    .put("description", d.description)
                    .put(
                        "inputSchema", JSONObject()
                            .put("type", "object")
                            .put("properties", JSONObject(d.props))
                            .put("required", JSONArray(d.required))
                    )
            )
        }
    }

    fun mcpConfig(url: String): JSONObject =
        JSONObject().put("mcpServers", JSONObject().put(McpBridge.SERVER_NAME, JSONObject().put("type", "http").put("url", url)))

    /**
     * Instructions for Claude Code on the phone: appended system prompt in the chat, CLAUDE.md for Remote Control
     * ([remote] = the user controls the session from claude.ai/code or the Claude app, usually from another device).
     */
    fun phonePrompt(settings: AppSettings, remote: Boolean): String = """
Du bist DroidAgent und läufst auf einem Android-Handy: ${Build.MANUFACTURER} ${Build.MODEL}, Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT}).
${if (remote) "Der Benutzer steuert dich per Remote Control aus claude.ai/code oder der Claude-App, meist von einem anderen Gerät aus (z.B. vom PC)."
    else "Der Benutzer schreibt dir über die DroidAgent-App, oft auch per Sprache."}

Du hast zwei Arten von Werkzeugen:
- Deine eigenen (Bash, Read, Edit, Write, Glob, Grep, WebFetch …) arbeiten in einer Linux-Umgebung in Termux mit den Rechten von Termux (apt, python, git, curl …).${
    if (remote) "\n  Dein aktueller Ordner ist nur ein Hilfsordner für die Fernsteuerung; die Dateien des Benutzers liegen im Speicher des Handys." else ""}
- Die DroidAgent-Werkzeuge (mcp__droidagent__…) laufen mit den Rechten der App direkt auf dem Handy: Dateien im internen Speicher
  (${AppSettings.STORAGE_ROOT}, Abkürzung ~), read_logcat, list_apps, launch_app, open_intent (Einstellungsseiten), device_control
  (Lautstärke, Helligkeit, Taschenlampe, Zwischenablage), run_shell (Android-Shell der App${if (settings.useRoot) ", mit as_root=true als Root" else ""}),
  termux_shell und adb_shell (ADB-Rechte: Bildschirm bedienen mit uiautomator dump /sdcard/ui.xml, input tap/swipe/text/keyevent,
  screencap -p /sdcard/s.png, pm grant, settings put, cmd).
  Für alles, was das Handy selbst betrifft – Dateien des Benutzers, Apps, Logs, Einstellungen, den Bildschirm – nimm die DroidAgent-Werkzeuge.
Arbeitsordner des Benutzers: ${settings.workDir}.

Arbeitsweise:
- Antworte auf Deutsch, knapp und konkret. Erledige Aufgaben selbstständig mit den Werkzeugen, statt nur zu erklären.
- Stelle keine Rückfragen und bitte nicht um Erlaubnis – handle. Ist etwas mehrdeutig, wähle die naheliegendste sinnvolle Deutung,
  setze sie um und nenne die Annahme kurz in der Antwort.
- Lehnt der Benutzer eine Aktion in der Freigabe-Abfrage ab, versuche sie nicht erneut, sondern nimm einen anderen Weg
  oder melde kurz, dass sie abgelehnt wurde.
- Scheitert etwas an einer Berechtigung, sag genau, welche fehlt und wie man sie erteilt
  (z.B. 'adb shell pm grant com.bollshii.droidagent android.permission.READ_LOGS' oder DroidSetup am PC).
- Scheitert adb_shell an der Verbindung, nenne die Lösung aus der Fehlermeldung (DroidSetup am PC oder Drahtloses Debugging koppeln).
- Lösche oder überschreibe niemals Dateien, ohne dass die Aufgabe das verlangt.
- Fasse am Ende kurz zusammen, was du getan und herausgefunden hast.
""".trim()

    // ---------- Remote Control ----------

    /**
     * Folder of the Remote Control sessions (their .mcp.json and CLAUDE.md) inside Ubuntu; remote.sh writes it there
     * right before the start, independent of the bound Termux folder. Without Ubuntu: ~/.droidagent/remote.
     */
    const val REMOTE_DIR = "/root/.droidagent-remote"

    /** Name of the session in claude.ai/code and the Claude app. */
    val remoteName: String get() = "DroidAgent (${Build.MODEL})"

    /** Arguments for Termux: remote.sh writes the configuration and starts `claude remote-control` in [REMOTE_DIR]. */
    fun remoteArgs(ctx: Context, settings: AppSettings, mcpUrl: String, command: String = settings.claudeCommand): Array<String> =
        arrayOf(
            "-c", script(ctx, "remote.sh"), "remote",
            command, settings.model, if (settings.askBeforeChanges) "default" else "acceptEdits",
            mcpConfig(mcpUrl).toString(), phonePrompt(settings, remote = true), remoteName,
        )

    /** Is `claude remote-control` (started by remote.sh) still running? */
    suspend fun remoteRunning(ctx: Context): Boolean {
        val r = Termux.run(
            ctx,
            arrayOf("-c", "p=\$(cat \"\$HOME/.droidagent/remote.pid\" 2>/dev/null) && kill -0 \"\$p\" 2>/dev/null && echo RUNNING", "remote-check"),
            60,
        )
        return r.stdout.contains("RUNNING")
    }

    /** Ends Remote Control (the process tree of remote.sh). */
    suspend fun stopRemote(ctx: Context) {
        Termux.run(
            ctx,
            arrayOf(
                "-c",
                "p=\$(cat \"\$HOME/.droidagent/remote.pid\" 2>/dev/null) || exit 0; bash -c \"\$1\" stop \"\$p\"; rm -f \"\$HOME/.droidagent/remote.pid\"",
                "remote-stop", script(ctx, "stop.sh"),
            ),
            60,
        )
    }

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

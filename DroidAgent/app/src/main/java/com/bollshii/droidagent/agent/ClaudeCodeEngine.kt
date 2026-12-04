package com.bollshii.droidagent.agent

import android.content.Context
import android.os.Build
import com.bollshii.droidagent.AppSettings
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.UUID
import kotlin.coroutines.coroutineContext

class ClaudeCodeError(message: String) : Exception(message)

/**
 * Answers requests with Claude Code in Termux, signed in with the user's Claude plan (no API key, no credit).
 * The process keeps running between requests (stream-json on stdin and stdout over a local connection) and gets
 * DroidAgent's tools as an MCP server. Permission prompts come back to DroidAgent and appear as the usual approval.
 */
class ClaudeCodeEngine(
    private val ctx: Context,
    private val tools: AgentTools,
    private val settings: AppSettings,
) : ChatEngine, BridgeBackend {

    private class Proc(val stream: BridgeStream, val signature: String, val exit: Deferred<Termux.Result>)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var bridge: McpBridge? = null
    @Volatile private var proc: Proc? = null
    @Volatile private var sessionId: String? = null
    @Volatile private var ui: AgentUi? = null
    private var idleStop: Job? = null
    private val sessionApproved = java.util.Collections.synchronizedSet(mutableSetOf<String>())
    private val toolNames = tools.defs.map { it.name }.toSet()

    override fun reset() {
        endProcess(kill = false)
        sessionId = null
        sessionApproved.clear()
    }

    override fun approveForSession(toolName: String) {
        sessionApproved += toolName
    }

    /** Stops a running request: the process is killed (the next request starts it again and resumes the conversation). */
    override fun abortStream() {
        if (ui != null) endProcess(kill = true)
    }

    override suspend fun run(userText: String, ui: AgentUi, spoken: Boolean): Unit = withContext(Dispatchers.IO) {
        idleStop?.cancel()
        this@ClaudeCodeEngine.ui = ui
        val text = if (spoken) "$userText\n\n${AgentEngine.VOICE_NOTE}" else userText
        try {
            var restarted = false
            while (true) {
                val p = ensureProcess()
                val parser = ClaudeStreamParser(ui, ::describe)
                val finished = send(p, text) && readTurn(p, parser)
                parser.sessionId?.let { sessionId = it }
                if (finished) {
                    settings.claudeCodeReady = true
                    parser.failure()?.let { throw ClaudeCodeError(it) }
                    break
                }
                endProcess(kill = true)
                // Ended between two requests (e.g. Termux was closed): start again once and resend.
                if (parser.events == 0 && parser.strayText().isEmpty() && !restarted) {
                    restarted = true
                    continue
                }
                throw ClaudeCodeError(explainEnd(parser.strayText()))
            }
        } finally {
            this@ClaudeCodeEngine.ui = null
            scheduleIdleStop()
        }
    }

    private fun send(p: Proc, text: String): Boolean {
        val msg = JSONObject()
            .put("type", "user")
            .put("session_id", "")
            .put("parent_tool_use_id", JSONObject.NULL)
            .put(
                "message", JSONObject().put("role", "user")
                    .put("content", JSONArray().put(JSONObject().put("type", "text").put("text", text)))
            )
        return try {
            p.stream.writeLine(msg.toString())
            true
        } catch (_: IOException) {
            false
        }
    }

    /** Reads Claude Code's output until the request is finished. False if the process ended before. */
    private suspend fun readTurn(p: Proc, parser: ClaudeStreamParser): Boolean {
        while (true) {
            coroutineContext.ensureActive()
            val line = try {
                p.stream.readLine()
            } catch (e: IOException) {
                if (!coroutineContext.isActive) throw CancellationException("Gestoppt")
                null
            } ?: run {
                if (!coroutineContext.isActive) throw CancellationException("Gestoppt")
                return false
            }
            if (parser.feed(line)) return true
        }
    }

    private fun signature() = listOf(
        settings.claudeCommand, settings.model, settings.effort, settings.askBeforeChanges, settings.workDir, settings.useRoot,
    ).joinToString("|")

    /** The running Claude Code process, started if needed (or restarted after the settings changed). */
    private suspend fun ensureProcess(): Proc {
        val sig = signature()
        proc?.let {
            if (it.signature == sig && !it.stream.isClosed && it.exit.isActive) return it
            endProcess(kill = false)
        }
        val b = bridge ?: McpBridge(this).also { bridge = it }
        val id = UUID.randomUUID().toString()
        val hello = b.expectStream(id)
        val mcp = JSONObject().put(
            "mcpServers", JSONObject().put(McpBridge.SERVER_NAME, JSONObject().put("type", "http").put("url", b.mcpUrl))
        )
        val args = arrayOf(
            "-c", ClaudeCode.script(ctx, "launch.sh"), "droidagent",
            b.port.toString(), b.token, id, settings.claudeCommand, systemPrompt(), mcp.toString(),
        ) + claudeArgs()
        val exit = scope.async { Termux.run(ctx, args, 7L * 24 * 3600) }
        val stream = try {
            withTimeoutOrNull(START_TIMEOUT_MS) {
                while (!hello.isCompleted && !exit.isCompleted) delay(100)
                if (hello.isCompleted) hello.await() else null
            }
        } catch (e: CancellationException) {
            // Stopped while starting: a process that connects later is closed again (it then ends by itself).
            b.cancelStream(id)
            scope.launch {
                try {
                    withTimeoutOrNull(5_000) { hello.await() }?.close()
                } catch (_: Exception) {
                }
            }
            throw e
        }
        if (stream == null) {
            b.cancelStream(id)
            if (exit.isCompleted) {
                val r = exit.await() // rethrows ToolError (Termux missing, no permission)
                throw ClaudeCodeError("Termux konnte Claude Code nicht starten.\n" + Termux.format(r, 0).trim())
            }
            exit.cancel()
            throw ClaudeCodeError(
                "Termux hat nicht reagiert. Termux einmal öffnen und erneut versuchen. Kommt nie eine Antwort: in Termux " +
                    "prüfen, ob 'allow-external-apps=true' in ~/.termux/termux.properties steht (DroidSetup Schritt 4)."
            )
        }
        return Proc(stream, sig, exit).also { proc = it }
    }

    private fun claudeArgs(): List<String> {
        val ask = settings.askBeforeChanges
        val a = mutableListOf(
            "-p", "--input-format", "stream-json", "--output-format", "stream-json", "--verbose", "--include-partial-messages",
            "--model", settings.model, "--effort", settings.effort,
            "--mcp-config", "${ClaudeCode.TERMUX_DIR}/mcp.json", "--strict-mcp-config",
            "--append-system-prompt-file", "${ClaudeCode.TERMUX_DIR}/system.txt",
            "--settings", "${ClaudeCode.TERMUX_DIR}/settings.json",
            "--permission-prompt-tool", McpBridge.PREFIX + McpBridge.PERMISSION_TOOL,
            "--permission-mode", if (ask) "default" else "acceptEdits",
        )
        // Automatic mode: everything runs without asking. (bypassPermissions is refused as root, which Ubuntu in proot is.)
        if (!ask) a += listOf("--allowedTools", "Bash,WebFetch,WebSearch,mcp__${McpBridge.SERVER_NAME}")
        sessionId?.let { a += listOf("--resume", it) }
        if (settings.workDir.none { it.isWhitespace() }) a += listOf("--add-dir", settings.workDir)
        return a
    }

    /** Ends the process: [kill] = right away (stop), otherwise it finishes by itself once its input ends. */
    @Synchronized
    private fun endProcess(kill: Boolean) {
        val p = proc ?: return
        proc = null
        p.stream.close()
        if (kill && p.stream.pid > 0) scope.launch {
            try {
                Termux.run(ctx, arrayOf("-c", ClaudeCode.script(ctx, "stop.sh"), "stop", p.stream.pid.toString()), 30)
            } catch (_: Exception) {
            }
        }
    }

    /** An idle Claude Code process uses memory: end it after a while; the next request resumes the conversation. */
    private fun scheduleIdleStop() {
        idleStop?.cancel()
        idleStop = scope.launch {
            delay(IDLE_STOP_MS)
            endProcess(kill = false)
        }
    }

    private fun explainEnd(output: String): String {
        val o = output.trim()
        return when {
            o.contains("proot-distro: command not found") || o.contains("not installed", true) ||
                o.contains("/root/.local/bin/claude") && o.contains("No such file") ->
                "Claude Code ist in Termux noch nicht installiert. Einstellungen → Claude-Anbindung → „Claude Code installieren“."
            o.contains("command not found") ->
                "Claude Code wurde nicht gefunden. Einstellungen → Claude-Anbindung: installieren oder den Startbefehl prüfen.\n$o"
            o.isEmpty() -> "Claude Code wurde unerwartet beendet."
            else -> "Claude Code wurde beendet:\n" + o.takeLast(1500)
        }
    }

    // ---------- display ----------

    /** Name shown in the chat (DroidAgent's tools without the MCP prefix) and a one-line summary. */
    private fun describe(name: String, input: JSONObject): Pair<String, String> {
        val display = name.removePrefix(McpBridge.PREFIX)
        return display to tools.summarize(display, input)
    }

    private fun needsApproval(display: String, input: JSONObject): Boolean = when (display) {
        "Bash", "Edit", "MultiEdit", "Write", "NotebookEdit" -> true
        in toolNames -> tools.needsApproval(display, input)
        else -> false
    }

    // ---------- BridgeBackend ----------

    override fun toolList(): JSONArray = JSONArray().apply {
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

    override suspend fun callTool(name: String, args: JSONObject): ToolOutcome = tools.execute(name, args)

    override suspend fun permission(toolName: String, input: JSONObject): String? {
        if (!settings.askBeforeChanges) return null
        val display = toolName.removePrefix(McpBridge.PREFIX)
        if (display in sessionApproved || !needsApproval(display, input)) return null
        val u = ui ?: return "Keine laufende Anfrage."
        return if (u.approve(display, tools.summarize(display, input), tools.approvalDetails(display, input))) null
        else "Der Benutzer hat diese Aktion abgelehnt."
    }

    // ---------- prompt ----------

    private fun systemPrompt(): String = """
Du bist DroidAgent und läufst auf einem Android-Handy: ${Build.MANUFACTURER} ${Build.MODEL}, Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT}).
Der Benutzer schreibt dir über die DroidAgent-App, oft auch per Sprache.

Du hast zwei Arten von Werkzeugen:
- Deine eigenen (Bash, Read, Edit, Write, Glob, Grep, WebFetch …) arbeiten in einer Linux-Umgebung in Termux mit den Rechten von Termux (apt, python, git, curl …).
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
- Lehnt der Benutzer eine Aktion in der Freigabe-Abfrage der App ab, versuche sie nicht erneut, sondern nimm einen anderen Weg
  oder melde kurz, dass sie abgelehnt wurde.
- Scheitert etwas an einer Berechtigung, sag genau, welche fehlt und wie man sie erteilt
  (z.B. 'adb shell pm grant com.bollshii.droidagent android.permission.READ_LOGS' oder DroidSetup am PC).
- Scheitert adb_shell an der Verbindung, nenne die Lösung aus der Fehlermeldung (DroidSetup am PC oder Drahtloses Debugging koppeln).
- Lösche oder überschreibe niemals Dateien, ohne dass die Aufgabe das verlangt.
- Fasse am Ende kurz zusammen, was du getan und herausgefunden hast.
""".trim()

    companion object {
        private const val START_TIMEOUT_MS = 120_000L
        private const val IDLE_STOP_MS = 10 * 60_000L
    }
}

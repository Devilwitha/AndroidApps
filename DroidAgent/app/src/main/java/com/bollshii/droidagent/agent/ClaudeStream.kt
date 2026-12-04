package com.bollshii.droidagent.agent

import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Turns Claude Code's stream-json output (one JSON object per line) into chat events for the UI.
 * One parser per request; [feed] returns true when the request is finished (result message).
 */
class ClaudeStreamParser(
    private val ui: AgentUi,
    /** Display name and one-line summary of a tool call, e.g. "Bash" and "$ ls". */
    private val describe: (name: String, input: JSONObject) -> Pair<String, String>,
) {
    var sessionId: String? = null
        private set
    var result: JSONObject? = null
        private set
    /** Number of JSON messages received. */
    var events = 0
        private set
    private val stray = ArrayDeque<String>()
    private var inMessage = false
    private var streamed = false
    private var limitWarned = false

    /** Lines that were not JSON (error output of Termux, proot or Claude Code). */
    fun strayText(): String = stray.joinToString("\n")

    fun feed(line: String): Boolean {
        val t = line.trim()
        if (t.isEmpty()) return false
        val o = if (t.startsWith("{")) try {
            JSONObject(t)
        } catch (_: Exception) {
            null
        } else null
        if (o == null) {
            stray.addLast(t.take(500))
            if (stray.size > 30) stray.removeFirst()
            return false
        }
        events++
        o.optString("session_id").takeIf { it.isNotEmpty() }?.let { sessionId = it }
        // Messages inside subagents are not shown; the subagent's call and result are.
        if (o.has("parent_tool_use_id") && !o.isNull("parent_tool_use_id")) return false
        when (o.optString("type")) {
            "system" -> system(o)
            "stream_event" -> o.optJSONObject("event")?.let { streamEvent(it) }
            // Claude Code's own error texts ("Not logged in · Please run /login") come again in the result, translated.
            "assistant" -> if (!o.optBoolean("is_api_error_message", false) && o.optString("error").isEmpty()) {
                o.optJSONObject("message")?.let { assistant(it) }
            }
            "user" -> o.optJSONObject("message")?.let { user(it) }
            "rate_limit_event" -> rateLimit(o.optJSONObject("rate_limit_info"))
            "result" -> {
                result = o
                return true
            }
        }
        return false
    }

    private fun system(o: JSONObject) {
        when (o.optString("subtype")) {
            "init" -> {
                val servers = o.optJSONArray("mcp_servers") ?: JSONArray()
                val own = (0 until servers.length()).mapNotNull { servers.optJSONObject(it) }
                    .firstOrNull { it.optString("name") == McpBridge.SERVER_NAME }
                val status = own?.optString("status") ?: "fehlt"
                if (status != "connected") {
                    ui.notice("DroidAgent-Werkzeuge sind nicht verbunden (MCP: $status). Claude Code arbeitet nur mit seinen eigenen Werkzeugen.")
                }
            }
            "api_retry" -> {
                val attempt = o.optInt("attempt", 0)
                val max = o.optInt("max_retries", 0)
                val status = o.opt("error_status")?.takeIf { it != JSONObject.NULL }?.let { " ($it)" } ?: ""
                ui.notice("Verbindungsproblem$status – neuer Versuch $attempt/$max …")
            }
            "compact_boundary" -> ui.notice("Die Unterhaltung wurde zusammengefasst, um Platz zu sparen.")
        }
    }

    private fun streamEvent(ev: JSONObject) {
        when (ev.optString("type")) {
            "message_start" -> {
                inMessage = true
                streamed = false
                ui.assistantTurnStarted()
            }
            "content_block_delta" -> {
                val d = ev.optJSONObject("delta") ?: return
                when (d.optString("type")) {
                    "text_delta" -> {
                        streamed = true
                        ui.textDelta(d.optString("text"))
                    }
                    "thinking_delta" -> {
                        streamed = true
                        ui.thinkingDelta(d.optString("thinking"))
                    }
                }
            }
            "message_stop" -> inMessage = false
        }
    }

    private fun assistant(msg: JSONObject) {
        val blocks = msg.optJSONArray("content") ?: return
        for (i in 0 until blocks.length()) {
            val b = blocks.optJSONObject(i) ?: continue
            when (b.optString("type")) {
                // Text and thinking normally arrive as deltas already; without them (older Claude Code) they come here.
                "text" -> if (!streamed) {
                    if (!inMessage) {
                        ui.assistantTurnStarted()
                        inMessage = true
                    }
                    ui.textDelta(b.optString("text"))
                }
                "thinking" -> if (!streamed) ui.thinkingDelta(b.optString("thinking"))
                "tool_use" -> {
                    val input = b.optJSONObject("input") ?: JSONObject()
                    val (name, summary) = describe(b.optString("name"), input)
                    ui.toolStarted(b.optString("id"), name, summary, input)
                }
            }
        }
    }

    private fun user(msg: JSONObject) {
        val blocks = msg.opt("content") as? JSONArray ?: return
        for (i in 0 until blocks.length()) {
            val b = blocks.optJSONObject(i) ?: continue
            if (b.optString("type") != "tool_result") continue
            ui.toolFinished(b.optString("tool_use_id"), resultText(b.opt("content")), b.optBoolean("is_error", false))
        }
    }

    private fun rateLimit(info: JSONObject?) {
        if (info == null) return
        val resets = info.optLong("resetsAt", 0L).takeIf { it > 0 }?.let {
            " – wieder verfügbar ab " + SimpleDateFormat("EEE HH:mm", Locale.GERMANY).format(Date(it * 1000))
        } ?: ""
        when (info.optString("status")) {
            "rejected" -> ui.notice("Das Nutzungslimit deines Claude-Abos ist erreicht$resets.")
            "allowed_warning" -> if (!limitWarned) {
                limitWarned = true
                ui.notice("Das Nutzungslimit deines Claude-Abos ist bald erreicht$resets.")
            }
        }
    }

    /** Error message of a finished request, or null if it succeeded. */
    fun failure(): String? {
        val r = result ?: return null
        if (!r.optBoolean("is_error", false) && r.optString("subtype") == "success") return null
        val text = r.optString("result").ifEmpty {
            r.optJSONArray("errors")?.let { e -> (0 until e.length()).joinToString("; ") { e.optString(it) } }.orEmpty()
        }
        return when {
            text.contains("/login") || text.contains("Not logged in", true) || text.contains("Invalid API key", true) ->
                "Claude Code ist nicht angemeldet. Einstellungen → Claude-Anbindung → „Anmelden“."
            r.optString("subtype") == "error_max_turns" -> "Abgebrochen: zu viele Schritte. Schreib 'weiter', um fortzufahren."
            text.isNotEmpty() -> "Claude Code: $text"
            else -> "Claude Code hat die Anfrage mit einem Fehler beendet (${r.optString("subtype")})."
        }
    }

    companion object {
        fun resultText(c: Any?): String = when (c) {
            null, JSONObject.NULL -> ""
            is String -> c
            is JSONArray -> (0 until c.length()).mapNotNull { c.optJSONObject(it) }.joinToString("\n") {
                when (it.optString("type")) {
                    "text" -> it.optString("text")
                    "image" -> "[Bild]"
                    else -> ""
                }
            }.trim()
            else -> c.toString()
        }
    }
}

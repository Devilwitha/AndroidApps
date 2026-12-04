package com.bollshii.droidagent.agent

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ClaudeStreamTest {
    private class Ui : AgentUi {
        val events = mutableListOf<String>()
        override fun assistantTurnStarted() { events += "turn" }
        override fun textDelta(text: String) { events += "text:$text" }
        override fun thinkingDelta(text: String) { events += "thinking:$text" }
        override fun toolStarted(id: String, name: String, summary: String, input: JSONObject?) { events += "tool:$name:$summary" }
        override fun toolFinished(id: String, output: String, isError: Boolean) { events += "done:$isError:$output" }
        override fun notice(text: String) { events += "notice:$text" }
        override suspend fun approve(name: String, summary: String, details: String) = true
    }

    private fun parser(ui: Ui) = ClaudeStreamParser(ui) { name, _ -> name to "" }

    /** Shape of Claude Code 2.1.336 without a sign-in (captured with stream-json). */
    @Test
    fun notSignedInShowsOnlyTheTranslatedError() {
        val ui = Ui()
        val p = parser(ui)
        p.feed("""{"type":"system","subtype":"init","session_id":"s1","mcp_servers":[{"name":"droidagent","status":"connected"}]}""")
        p.feed("""{"type":"system","subtype":"status","status":"requesting","session_id":"s1"}""")
        p.feed(
            """{"type":"assistant","parent_tool_use_id":null,"session_id":"s1","error":"authentication_failed",""" +
                """"is_api_error_message":true,"api_error":"no_credential","message":{"model":"<synthetic>","role":"assistant",""" +
                """"type":"message","content":[{"type":"text","text":"Not logged in · Please run /login"}]}}""",
        )
        val done = p.feed("""{"type":"result","subtype":"success","is_error":true,"result":"Not logged in · Please run /login","session_id":"s1"}""")
        assertTrue(done)
        assertEquals(emptyList<String>(), ui.events)
        assertEquals("s1", p.sessionId)
        assertEquals("Claude Code ist nicht angemeldet. Einstellungen → Claude-Anbindung → „Anmelden“.", p.failure())
    }

    @Test
    fun streamedTextToolsAndResult() {
        val ui = Ui()
        val p = parser(ui)
        p.feed("""{"type":"system","subtype":"init","session_id":"s2","mcp_servers":[{"name":"droidagent","status":"failed"}]}""")
        p.feed("""{"type":"stream_event","parent_tool_use_id":null,"event":{"type":"message_start","message":{}}}""")
        p.feed("""{"type":"stream_event","parent_tool_use_id":null,"event":{"type":"content_block_delta","index":0,"delta":{"type":"text_delta","text":"Hallo"}}}""")
        // The complete message repeats the streamed text: it must not appear twice.
        p.feed(
            """{"type":"assistant","parent_tool_use_id":null,"message":{"content":[{"type":"text","text":"Hallo"},""" +
                """{"type":"tool_use","id":"t1","name":"Bash","input":{"command":"ls"}}]}}""",
        )
        p.feed("""{"type":"stream_event","parent_tool_use_id":null,"event":{"type":"message_stop"}}""")
        p.feed("""{"type":"user","parent_tool_use_id":null,"message":{"content":[{"type":"tool_result","tool_use_id":"t1","content":[{"type":"text","text":"a.txt"}]}]}}""")
        // Messages of a subagent are not shown.
        p.feed("""{"type":"assistant","parent_tool_use_id":"t9","message":{"content":[{"type":"text","text":"intern"}]}}""")
        p.feed("kein JSON")
        assertTrue(p.feed("""{"type":"result","subtype":"success","is_error":false,"result":"Hallo"}"""))
        assertEquals(null, p.failure())
        assertEquals("kein JSON", p.strayText())
        assertEquals(
            listOf(
                "notice:DroidAgent-Werkzeuge sind nicht verbunden (MCP: failed). Claude Code arbeitet nur mit seinen eigenen Werkzeugen.",
                "turn",
                "text:Hallo",
                "tool:Bash:",
                "done:false:a.txt",
            ),
            ui.events,
        )
    }
}

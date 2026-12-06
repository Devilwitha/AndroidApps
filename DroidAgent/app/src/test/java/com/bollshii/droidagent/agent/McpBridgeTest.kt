package com.bollshii.droidagent.agent

import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.net.HttpURLConnection
import java.net.Socket
import java.net.URL
import java.nio.file.Files
import java.util.concurrent.TimeUnit

class McpBridgeTest {

    private val asked = mutableListOf<String>()

    private val backend = object : BridgeBackend {
        override fun toolList() = JSONArray().put(
            JSONObject().put("name", "echo").put("description", "Gibt den Text zurück")
                .put("inputSchema", JSONObject().put("type", "object").put("properties", JSONObject().put("text", JSONObject().put("type", "string"))))
        )

        override suspend fun callTool(name: String, args: JSONObject) =
            if (name == "echo") ToolOutcome(args.optString("text")) else ToolOutcome("unbekannt: $name", true)

        override suspend fun permission(toolName: String, input: JSONObject): String? {
            asked += toolName
            return if (toolName == "Bash") "abgelehnt" else null
        }
    }

    private fun post(url: String, body: JSONObject): Pair<Int, String> {
        val c = URL(url).openConnection() as HttpURLConnection
        c.requestMethod = "POST"
        c.doOutput = true
        c.setRequestProperty("Content-Type", "application/json")
        c.setRequestProperty("Accept", "application/json, text/event-stream")
        c.outputStream.use { it.write(body.toString().toByteArray()) }
        val code = c.responseCode
        val text = (if (code < 400) c.inputStream else c.errorStream)?.bufferedReader()?.readText().orEmpty()
        return code to text
    }

    private fun rpc(id: Int, method: String, params: JSONObject = JSONObject()) =
        JSONObject().put("jsonrpc", "2.0").put("id", id).put("method", method).put("params", params)

    /** The JSON-RPC message inside a server-sent event response. */
    private fun sse(text: String) = JSONObject(text.lines().first { it.startsWith("data: ") }.removePrefix("data: "))

    @Test
    fun speaksMcp() {
        val b = McpBridge(backend)
        try {
            val (c1, init) = post(b.mcpUrl, rpc(1, "initialize", JSONObject().put("protocolVersion", "2025-06-18")))
            assertEquals(200, c1)
            assertEquals("droidagent", JSONObject(init).getJSONObject("result").getJSONObject("serverInfo").getString("name"))
            assertEquals("2025-06-18", JSONObject(init).getJSONObject("result").getString("protocolVersion"))

            val (c2, _) = post(b.mcpUrl, JSONObject().put("jsonrpc", "2.0").put("method", "notifications/initialized"))
            assertEquals(202, c2)

            val (_, list) = post(b.mcpUrl, rpc(2, "tools/list"))
            val names = JSONObject(list).getJSONObject("result").getJSONArray("tools").let { a -> (0 until a.length()).map { a.getJSONObject(it).getString("name") } }
            assertEquals(listOf("echo", McpBridge.PERMISSION_TOOL), names)

            val (_, call) = post(b.mcpUrl, rpc(3, "tools/call", JSONObject().put("name", "echo").put("arguments", JSONObject().put("text", "hallo"))))
            val res = sse(call).getJSONObject("result")
            assertEquals("hallo", res.getJSONArray("content").getJSONObject(0).getString("text"))
            assertEquals(false, res.getBoolean("isError"))

            val deny = sse(post(b.mcpUrl, rpc(4, "tools/call", JSONObject().put("name", McpBridge.PERMISSION_TOOL)
                .put("arguments", JSONObject().put("tool_name", "Bash").put("input", JSONObject().put("command", "ls"))))).second)
            val decision = JSONObject(deny.getJSONObject("result").getJSONArray("content").getJSONObject(0).getString("text"))
            assertEquals("deny", decision.getString("behavior"))
            assertEquals("abgelehnt", decision.getString("message"))

            val allow = sse(post(b.mcpUrl, rpc(5, "tools/call", JSONObject().put("name", McpBridge.PERMISSION_TOOL)
                .put("arguments", JSONObject().put("tool_name", "Edit").put("input", JSONObject().put("file_path", "/x"))))).second)
            val ok = JSONObject(allow.getJSONObject("result").getJSONArray("content").getJSONObject(0).getString("text"))
            assertEquals("allow", ok.getString("behavior"))
            assertEquals("/x", ok.getJSONObject("updatedInput").getString("file_path"))
            assertEquals(listOf("Bash", "Edit"), asked)

            val (bad, _) = post("http://127.0.0.1:${b.port}/mcp/falsch", rpc(6, "tools/list"))
            assertEquals(404, bad)
            val get = (URL(b.mcpUrl).openConnection() as HttpURLConnection).responseCode
            assertEquals(405, get)
        } finally {
            b.close()
        }
    }

    @Test
    fun acceptsProcessStream() = runBlocking {
        val b = McpBridge(backend)
        try {
            val waiting = b.expectStream("run1")
            Socket("127.0.0.1", b.port).use { s ->
                s.getOutputStream().write("DROIDAGENT ${b.token} run1 4242\n{\"type\":\"system\"}\n".toByteArray())
                s.getOutputStream().flush()
                val stream = withTimeout(5_000) { waiting.await() }
                assertEquals(4242, stream.pid)
                assertEquals("{\"type\":\"system\"}", stream.readLine())
                stream.writeLine("{\"type\":\"user\"}")
                assertEquals("{\"type\":\"user\"}", s.getInputStream().bufferedReader().readLine())
            }
            // A wrong token is refused.
            val other = b.expectStream("run2")
            Socket("127.0.0.1", b.port).use { s ->
                s.getOutputStream().write("DROIDAGENT falsch run2 1\n".toByteArray())
                s.getOutputStream().flush()
                assertEquals(-1, s.getInputStream().read())
            }
            assertTrue(!other.isCompleted)
        } finally {
            b.close()
        }
    }

    /** UI that records what the stream parser reports. */
    private class RecordingUi : AgentUi {
        val events = mutableListOf<String>()
        val text = StringBuilder()
        override fun assistantTurnStarted() { events += "turn" }
        override fun textDelta(text: String) { this.text.append(text) }
        override fun thinkingDelta(text: String) {}
        override fun toolStarted(id: String, name: String, summary: String, input: JSONObject?) { events += "start:$name" }
        override fun toolFinished(id: String, output: String, isError: Boolean) { events += "done:$output:$isError" }
        override fun notice(text: String) { events += "notice:$text" }
        override suspend fun approve(name: String, summary: String, details: String) = true
    }

    /**
     * Real Claude Code, signed in (only when CLAUDE_BIN is set and CLAUDE_AUTH_TEST=1; uses the signed-in account with
     * Haiku for two short requests): tool call over MCP, permission prompt answered by the bridge, stream parsing.
     */
    @Test
    fun realClaudeCodeToolsAndPermissions() {
        val bin = System.getenv("CLAUDE_BIN")
        assumeTrue("CLAUDE_BIN/CLAUDE_AUTH_TEST nicht gesetzt", !bin.isNullOrBlank() && File(bin).exists() && System.getenv("CLAUDE_AUTH_TEST") == "1")
        val b = McpBridge(backend)
        val dir = Files.createTempDirectory("cc-auth").toFile()
        try {
            val mcp = File(dir, "mcp.json").apply {
                writeText(JSONObject().put("mcpServers", JSONObject().put("droidagent", JSONObject().put("type", "http").put("url", b.mcpUrl))).toString())
            }
            val settings = File(dir, "settings.json").apply {
                writeText("{\"env\":{\"ENABLE_TOOL_SEARCH\":\"false\",\"MCP_TOOL_TIMEOUT\":\"3600000\"}}")
            }
            val p = ProcessBuilder(
                bin, "-p", "--input-format", "stream-json", "--output-format", "stream-json", "--verbose", "--include-partial-messages",
                "--model", "claude-haiku-5-5", "--effort", "low", "--mcp-config", mcp.path, "--strict-mcp-config", "--settings", settings.path,
                "--setting-sources", "", "--no-session-persistence",
                "--permission-prompt-tool", McpBridge.PREFIX + McpBridge.PERMISSION_TOOL, "--permission-mode", "default",
            ).directory(dir).redirectErrorStream(true).start()
            fun send(line: String) {
                p.outputStream.write((line + "\n").toByteArray())
                p.outputStream.flush()
            }
            val reader = p.inputStream.bufferedReader(Charsets.UTF_8)
            val all = mutableListOf<String>()
            fun turn(text: String, images: List<ImageData> = emptyList()): Pair<RecordingUi, ClaudeStreamParser> {
                val ui = RecordingUi()
                val parser = ClaudeStreamParser(ui) { n, _ -> n.removePrefix(McpBridge.PREFIX) to "" }
                send(ClaudeCodeEngine.userMessage(text, images))
                while (true) {
                    val line = reader.readLine() ?: break
                    all += line
                    if (parser.feed(line)) break
                }
                return ui to parser
            }
            val (ui1, p1) = turn("Rufe genau einmal das Werkzeug mcp__droidagent__echo mit text='pong' auf und antworte dann nur mit dem Ergebnis.")
            val (ui2, p2) = turn("Lege jetzt mit dem Bash-Werkzeug genau einmal den Ordner 'neu' an (mkdir neu). Wird es abgelehnt, antworte nur mit ABGELEHNT.")
            // An image in full size (longer edge 1568 px, like DroidAgent sends): one long stream-json line.
            val image = ImageData("image/png", redPng())
            val (ui3, p3) = turn("Welche Farbe hat dieses Bild überwiegend? Antworte nur mit einem deutschen Farbwort.", listOf(image))
            p.outputStream.close()
            p.waitFor(20, TimeUnit.SECONDS)
            p.destroyForcibly()
            File(System.getProperty("java.io.tmpdir"), "cc-auth-test.log").writeText(all.joinToString("\n"))
            assertTrue(ui1.events.toString(), "start:echo" in ui1.events)
            assertTrue("Werkzeugsuche sollte aus sein: " + ui1.events, ui1.events.none { it == "start:ToolSearch" })
            assertTrue(ui1.events.toString(), "done:pong:false" in ui1.events)
            assertTrue(ui1.text.toString(), ui1.text.contains("pong"))
            assertEquals(null, p1.failure())
            assertTrue(asked.toString(), "mcp__droidagent__echo" in asked)
            assertTrue(asked.toString(), "Bash" in asked)
            assertTrue(ui2.events.toString(), ui2.events.any { it.startsWith("done:") && it.endsWith(":true") })
            assertTrue(ui2.text.toString(), ui2.text.contains("ABGELEHNT"))
            assertEquals(p1.sessionId, p2.sessionId)
            assertEquals(null, p3.failure())
            assertTrue("Bild nicht erkannt (${image.base64.length / 1024} KB): " + ui3.text, ui3.text.toString().lowercase().contains("rot"))
        } finally {
            b.close()
            dir.deleteRecursively()
        }
    }

    /**
     * Real Claude Code against the bridge (only when CLAUDE_BIN points to a claude binary). Runs signed out with an
     * empty configuration folder, so no account is used: checks that Claude Code connects to the MCP server and
     * lists its tools before the request fails for lack of a sign-in.
     */
    @Test
    fun realClaudeCodeConnects() {
        val bin = System.getenv("CLAUDE_BIN")
        assumeTrue("CLAUDE_BIN nicht gesetzt", !bin.isNullOrBlank() && File(bin).exists())
        val b = McpBridge(backend)
        val dir = Files.createTempDirectory("cc-test").toFile()
        try {
            val mcp = File(dir, "mcp.json").apply {
                writeText(JSONObject().put("mcpServers", JSONObject().put("droidagent", JSONObject().put("type", "http").put("url", b.mcpUrl))).toString())
            }
            val pb = ProcessBuilder(
                bin, "-p", "--input-format", "stream-json", "--output-format", "stream-json", "--verbose", "--include-partial-messages",
                "--model", "claude-haiku-5-5", "--mcp-config", mcp.path, "--strict-mcp-config",
                "--permission-prompt-tool", McpBridge.PREFIX + McpBridge.PERMISSION_TOOL, "--permission-mode", "default",
            ).directory(dir).redirectErrorStream(true)
            pb.environment().apply {
                remove("ANTHROPIC_API_KEY"); remove("CLAUDE_CODE_OAUTH_TOKEN"); remove("ANTHROPIC_AUTH_TOKEN")
                put("CLAUDE_CONFIG_DIR", File(dir, "config").path)
            }
            val p = pb.start()
            p.outputStream.write(
                (JSONObject().put("type", "user").put("session_id", "").put("parent_tool_use_id", JSONObject.NULL)
                    .put("message", JSONObject().put("role", "user").put("content", JSONArray().put(JSONObject().put("type", "text").put("text", "hallo"))))
                    .toString() + "\n").toByteArray()
            )
            p.outputStream.flush()
            val lines = mutableListOf<String>()
            val reader = Thread {
                p.inputStream.bufferedReader().forEachLine { lines += it }
            }.apply { start() }
            val deadline = System.currentTimeMillis() + 60_000
            while (System.currentTimeMillis() < deadline && lines.none { it.contains("\"type\":\"result\"") }) Thread.sleep(200)
            p.outputStream.close()
            p.waitFor(10, TimeUnit.SECONDS)
            p.destroyForcibly()
            reader.join(2_000)
            File(System.getProperty("java.io.tmpdir"), "cc-bridge-test.log").writeText(lines.joinToString("\n"))
            val init = lines.mapNotNull { runCatching { JSONObject(it) }.getOrNull() }
                .firstOrNull { it.optString("type") == "system" && it.optString("subtype") == "init" }
            assertTrue("Keine init-Nachricht:\n" + lines.take(20).joinToString("\n"), init != null)
            val server = init!!.getJSONArray("mcp_servers").let { a -> (0 until a.length()).map { a.getJSONObject(it) } }
                .first { it.getString("name") == "droidagent" }
            assertEquals("connected", server.getString("status"))
            val tools = init.getJSONArray("tools").let { a -> (0 until a.length()).map { a.getString(it) } }
            assertTrue(tools.toString(), "mcp__droidagent__echo" in tools)
            val result = lines.mapNotNull { runCatching { JSONObject(it) }.getOrNull() }.firstOrNull { it.optString("type") == "result" }
            assertTrue("Kein Ergebnis", result != null)
        } finally {
            b.close()
            dir.deleteRecursively()
        }
    }

    /**
     * A red PNG of 1568 x 1000 pixels with noisy 8x8 blocks (the size DroidAgent sends), written by hand: unit tests
     * compile against android.jar, which has no java.awt / ImageIO.
     */
    private fun redPng(): String {
        val w = 1568
        val h = 1000
        val rnd = java.util.Random(1)
        val rows = Array(h / 8 + 1) {
            ByteArray(1 + w * 3).also { row -> // first byte: filter type 0
                for (bx in 0 until w step 8) {
                    val n = rnd.nextInt(40)
                    for (x in bx until minOf(bx + 8, w)) {
                        row[1 + x * 3] = (215 + n).toByte()
                        row[2 + x * 3] = n.toByte()
                        row[3 + x * 3] = n.toByte()
                    }
                }
            }
        }
        val raw = java.io.ByteArrayOutputStream()
        for (y in 0 until h) raw.write(rows[y / 8])
        val deflater = java.util.zip.Deflater(6).apply { setInput(raw.toByteArray()); finish() }
        val idat = java.io.ByteArrayOutputStream()
        val buf = ByteArray(65536)
        while (!deflater.finished()) idat.write(buf, 0, deflater.deflate(buf))
        deflater.end()
        fun chunk(type: String, data: ByteArray): ByteArray {
            val crc = java.util.zip.CRC32().apply { update(type.toByteArray()); update(data) }
            return java.nio.ByteBuffer.allocate(12 + data.size).putInt(data.size).put(type.toByteArray()).put(data)
                .putInt(crc.value.toInt()).array()
        }
        val header = java.nio.ByteBuffer.allocate(13).putInt(w).putInt(h).put(8).put(2).put(0).put(0).put(0).array()
        val png = java.io.ByteArrayOutputStream().apply {
            write(byteArrayOf(0x89.toByte(), 'P'.code.toByte(), 'N'.code.toByte(), 'G'.code.toByte(), 13, 10, 26, 10))
            write(chunk("IHDR", header))
            write(chunk("IDAT", idat.toByteArray()))
            write(chunk("IEND", ByteArray(0)))
        }
        return java.util.Base64.getEncoder().encodeToString(png.toByteArray())
    }
}

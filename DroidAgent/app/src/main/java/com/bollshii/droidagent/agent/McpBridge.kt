package com.bollshii.droidagent.agent

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap
import kotlin.concurrent.thread

/** What the bridge offers Claude Code: DroidAgent's tools and the decisions on permission prompts. */
interface BridgeBackend {
    /** MCP tool objects (name, description, inputSchema). */
    fun toolList(): JSONArray

    suspend fun callTool(name: String, args: JSONObject): ToolOutcome

    /** Permission prompt of Claude Code for [toolName]: null = allow, otherwise the reason for the refusal. */
    suspend fun permission(toolName: String, input: JSONObject): String?
}

/** The connection of a Claude Code process started in Termux: its stdin and stdout (stream-json). */
class BridgeStream(private val socket: Socket, private val input: InputStream, val pid: Int) {
    private val output: OutputStream = socket.getOutputStream()

    val isClosed: Boolean get() = socket.isClosed

    fun readLine(): String? = McpBridge.readLine(input, Int.MAX_VALUE)

    @Synchronized
    fun writeLine(line: String) {
        output.write((line + "\n").toByteArray(Charsets.UTF_8))
        output.flush()
    }

    fun close() {
        try {
            socket.close()
        } catch (_: Exception) {
        }
    }
}

/**
 * Local server on 127.0.0.1 for Claude Code running in Termux:
 * - an MCP server (Streamable HTTP, JSON-RPC) at /mcp/<token> with DroidAgent's tools and the permission prompt tool,
 * - raw connections that start with "DROIDAGENT <token> <id> <pid>": stdin/stdout of a started Claude Code process.
 * The random token keeps other apps on the phone out.
 */
class McpBridge(
    private val backend: BridgeBackend,
    /** Port to try first (0 = any free port); Remote Control keeps its port so sessions find it again after a restart. */
    preferredPort: Int = 0,
    val token: String = newToken(),
) {
    private val server = bind(preferredPort)
    val port: Int get() = server.localPort
    val mcpUrl: String get() = "http://127.0.0.1:$port/mcp/$token"
    private val waiting = ConcurrentHashMap<String, CompletableDeferred<BridgeStream>>()

    init {
        thread(isDaemon = true, name = "droidagent-bridge") {
            while (!server.isClosed) {
                val s = try {
                    server.accept()
                } catch (_: IOException) {
                    break
                }
                thread(isDaemon = true, name = "droidagent-bridge-conn") { handle(s) }
            }
        }
    }

    /** Waits for the process with this [id] to connect. */
    fun expectStream(id: String): CompletableDeferred<BridgeStream> =
        CompletableDeferred<BridgeStream>().also { waiting[id] = it }

    fun cancelStream(id: String) {
        waiting.remove(id)?.cancel()
    }

    fun close() {
        try {
            server.close()
        } catch (_: Exception) {
        }
    }

    private fun tokenOk(t: String) = MessageDigest.isEqual(t.toByteArray(), token.toByteArray())

    private fun handle(s: Socket) {
        var keepOpen = false
        try {
            val input = s.getInputStream().buffered()
            val first = readLine(input, 8192) ?: return
            if (first.startsWith("DROIDAGENT ")) {
                val p = first.split(' ')
                if (p.size >= 4 && tokenOk(p[1])) {
                    val target = waiting.remove(p[2])
                    if (target != null) {
                        keepOpen = target.complete(BridgeStream(s, input, p[3].toIntOrNull() ?: -1))
                    }
                }
                return
            }
            var line: String? = first
            while (line != null) {
                if (line.isNotEmpty() && !serveHttp(s, input, line)) break
                line = readLine(input, 8192)
            }
        } catch (_: Exception) {
        } finally {
            if (!keepOpen) try {
                s.close()
            } catch (_: Exception) {
            }
        }
    }

    /** Answers one HTTP request. Returns false when the connection is to be closed. */
    private fun serveHttp(s: Socket, input: InputStream, requestLine: String): Boolean {
        val parts = requestLine.split(' ')
        val out = s.getOutputStream()
        if (parts.size < 3) {
            respond(out, 400, "Bad Request", "text/plain", "bad request".toByteArray(), close = true)
            return false
        }
        val method = parts[0]
        val path = parts[1].substringBefore('?')
        val headers = HashMap<String, String>()
        while (true) {
            val h = readLine(input, 65536) ?: return false
            if (h.isEmpty()) break
            val i = h.indexOf(':')
            if (i > 0) headers[h.substring(0, i).trim().lowercase()] = h.substring(i + 1).trim()
        }
        val body = if (headers["transfer-encoding"]?.contains("chunked", ignoreCase = true) == true) readChunked(input)
        else readExact(input, headers["content-length"]?.toIntOrNull() ?: 0)
        val close = headers["connection"].equals("close", ignoreCase = true)

        if (!path.startsWith("/mcp/") || !tokenOk(path.removePrefix("/mcp/"))) {
            respond(out, 404, "Not Found", "text/plain", "not found".toByteArray(), close)
            return !close
        }
        when (method) {
            "POST" -> {}
            "DELETE" -> {
                respond(out, 200, "OK", null, ByteArray(0), close)
                return !close
            }
            else -> {
                // No server-initiated stream (GET): the client then works with POST requests only.
                respond(out, 405, "Method Not Allowed", "text/plain", "method not allowed".toByteArray(), close, "Allow: POST, DELETE\r\n")
                return !close
            }
        }
        val msg = try {
            JSONTokener(String(body, Charsets.UTF_8)).nextValue()
        } catch (_: Exception) {
            null
        }
        if (msg !is JSONObject) {
            val err = rpcError(JSONObject.NULL, -32700, "Parse error")
            respond(out, 400, "Bad Request", "application/json", err.toString().toByteArray(), close)
            return !close
        }
        // Notifications and responses get no answer.
        if (!msg.has("id") || !msg.has("method")) {
            respond(out, 202, "Accepted", null, ByteArray(0), close)
            return !close
        }
        if (msg.optString("method") == "tools/call") {
            streamToolCall(out, msg)
            return false
        }
        respond(out, 200, "OK", "application/json", rpc(msg).toString().toByteArray(Charsets.UTF_8), close)
        return !close
    }

    private fun rpc(msg: JSONObject): JSONObject {
        val id = msg.get("id")
        val params = msg.optJSONObject("params") ?: JSONObject()
        return when (msg.optString("method")) {
            "initialize" -> rpcResult(
                id, JSONObject()
                    .put("protocolVersion", params.optString("protocolVersion").ifEmpty { PROTOCOL_VERSION })
                    .put("capabilities", JSONObject().put("tools", JSONObject().put("listChanged", false)))
                    .put("serverInfo", JSONObject().put("name", SERVER_NAME).put("version", "1.0"))
            )
            "ping" -> rpcResult(id, JSONObject())
            "tools/list" -> {
                val list = backend.toolList()
                list.put(
                    JSONObject()
                        .put("name", PERMISSION_TOOL)
                        .put("description", "Nur für Claude Code selbst (Freigabe-Abfragen an den Benutzer). Nicht aufrufen.")
                        .put(
                            "inputSchema", JSONObject()
                                .put("type", "object")
                                .put(
                                    "properties", JSONObject()
                                        .put("tool_name", JSONObject().put("type", "string"))
                                        .put("input", JSONObject().put("type", "object"))
                                        .put("tool_use_id", JSONObject().put("type", "string"))
                                )
                                .put("required", JSONArray().put("tool_name").put("input"))
                        )
                )
                rpcResult(id, JSONObject().put("tools", list))
            }
            else -> rpcError(id, -32601, "Method not found: ${msg.optString("method")}")
        }
    }

    /**
     * Tool calls can take long (approval by the user, long shell commands): the answer comes as a server-sent
     * event, with keep-alive comments every 15 s so no HTTP timeout ends the call early.
     */
    private fun streamToolCall(out: OutputStream, msg: JSONObject) {
        val id = msg.get("id")
        val params = msg.optJSONObject("params") ?: JSONObject()
        val name = params.optString("name")
        val args = params.optJSONObject("arguments") ?: JSONObject()
        out.write(
            ("HTTP/1.1 200 OK\r\nContent-Type: text/event-stream\r\nCache-Control: no-cache\r\nConnection: close\r\n\r\n")
                .toByteArray()
        )
        out.flush()
        runBlocking {
            val job = async(Dispatchers.IO) { callTool(name, args) }
            try {
                while (true) {
                    val result = withTimeoutOrNull(15_000) { job.await() }
                    if (result != null) {
                        out.write(("event: message\ndata: " + rpcResult(id, result) + "\n\n").toByteArray(Charsets.UTF_8))
                        out.flush()
                        break
                    }
                    out.write(": keepalive\n\n".toByteArray())
                    out.flush()
                }
            } catch (e: IOException) {
                job.cancel()
            }
        }
    }

    private suspend fun callTool(name: String, args: JSONObject): JSONObject {
        if (name == PERMISSION_TOOL) {
            val input = args.optJSONObject("input") ?: JSONObject()
            val refusal = try {
                backend.permission(args.optString("tool_name"), input)
            } catch (e: Exception) {
                "Freigabe fehlgeschlagen: ${e.message}"
            }
            val decision = if (refusal == null) JSONObject().put("behavior", "allow").put("updatedInput", input)
            else JSONObject().put("behavior", "deny").put("message", refusal)
            return content(decision.toString(), false)
        }
        val outcome = try {
            backend.callTool(name, args)
        } catch (e: Exception) {
            ToolOutcome("${e.javaClass.simpleName}: ${e.message}", true)
        }
        return content(outcome.text.ifEmpty { "(leer)" }, outcome.isError)
    }

    private fun content(text: String, isError: Boolean) = JSONObject()
        .put("content", JSONArray().put(JSONObject().put("type", "text").put("text", text)))
        .put("isError", isError)

    private fun rpcResult(id: Any, result: JSONObject) = JSONObject().put("jsonrpc", "2.0").put("id", id).put("result", result)

    private fun rpcError(id: Any, code: Int, message: String) = JSONObject().put("jsonrpc", "2.0").put("id", id)
        .put("error", JSONObject().put("code", code).put("message", message))

    private fun respond(
        out: OutputStream, code: Int, reason: String, type: String?, body: ByteArray, close: Boolean, extra: String = "",
    ) {
        val head = StringBuilder("HTTP/1.1 $code $reason\r\n")
        if (type != null) head.append("Content-Type: $type\r\n")
        head.append("Content-Length: ${body.size}\r\n")
        head.append(if (close) "Connection: close\r\n" else "Connection: keep-alive\r\n")
        head.append(extra).append("\r\n")
        out.write(head.toString().toByteArray())
        out.write(body)
        out.flush()
    }

    companion object {
        const val SERVER_NAME = "droidagent"
        const val PERMISSION_TOOL = "permission_prompt"
        const val PREFIX = "mcp__${SERVER_NAME}__"
        const val PROTOCOL_VERSION = "2025-06-18"

        /** Secret part of the URL: only processes that got the configuration can call the tools. */
        fun newToken(): String = ByteArray(24).also { SecureRandom().nextBytes(it) }.joinToString("") { "%02x".format(it) }

        private fun bind(port: Int): ServerSocket {
            val local = InetAddress.getByName("127.0.0.1")
            return try {
                ServerSocket(port, 16, local)
            } catch (e: IOException) {
                if (port == 0) throw e
                ServerSocket(0, 16, local)
            }
        }

        /** Reads one line (without CR/LF) as UTF-8; null at the end of the stream. */
        fun readLine(input: InputStream, max: Int): String? {
            val buf = ByteArrayOutputStream()
            while (true) {
                val b = input.read()
                if (b < 0) return if (buf.size() == 0) null else buf.toString("UTF-8")
                if (b == '\n'.code) break
                buf.write(b)
                if (buf.size() > max) throw IOException("Zeile zu lang")
            }
            val bytes = buf.toByteArray()
            val n = if (bytes.isNotEmpty() && bytes.last() == '\r'.code.toByte()) bytes.size - 1 else bytes.size
            return String(bytes, 0, n, Charsets.UTF_8)
        }

        private fun readExact(input: InputStream, n: Int): ByteArray {
            val out = ByteArray(n)
            var off = 0
            while (off < n) {
                val r = input.read(out, off, n - off)
                if (r < 0) throw IOException("Verbindung beendet")
                off += r
            }
            return out
        }

        private fun readChunked(input: InputStream): ByteArray {
            val out = ByteArrayOutputStream()
            while (true) {
                val size = (readLine(input, 1024) ?: throw IOException("Verbindung beendet")).substringBefore(';').trim().toInt(16)
                if (size == 0) {
                    while (!(readLine(input, 65536) ?: "").isEmpty()) Unit
                    return out.toByteArray()
                }
                out.write(readExact(input, size))
                readLine(input, 16)
            }
        }
    }
}

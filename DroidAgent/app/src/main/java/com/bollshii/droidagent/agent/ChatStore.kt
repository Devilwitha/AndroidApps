package com.bollshii.droidagent.agent

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Base64
import androidx.compose.runtime.mutableStateOf
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File

/** One saved chat in the list (without its messages). */
class ChatMeta(val id: String, val title: String, val updated: Long, val messages: Int)

/** A chat read back from storage: its messages and Claude Code's session (to continue the conversation). */
class SavedChat(val meta: ChatMeta, val items: List<ChatItem>, val planSession: String?)

/**
 * Keeps the chats in the app's private storage: `chats/index.json` is the list, `chats/<id>.json` one chat with its
 * messages, the Claude Code session it belongs to and small previews of the attached images. Long tool output is
 * shortened; the chat stays readable and can be continued, it is not a full log.
 */
class ChatStore(private val dir: File) {
    constructor(ctx: Context) : this(File(ctx.filesDir, "chats"))

    private val index get() = File(dir, "index.json")

    @Synchronized
    fun list(): List<ChatMeta> {
        val arr = try {
            JSONArray(index.readText())
        } catch (_: Exception) {
            return rebuildIndex()
        }
        return (0 until arr.length()).mapNotNull { arr.optJSONObject(it)?.let(::meta) }.sortedByDescending { it.updated }
    }

    @Synchronized
    fun load(id: String): SavedChat? {
        val o = try {
            JSONObject(file(id).readText())
        } catch (_: Exception) {
            return null
        }
        val arr = o.optJSONArray("items") ?: JSONArray()
        val items = (0 until arr.length()).mapNotNull { arr.optJSONObject(it)?.let(::decode) }
        return SavedChat(meta(o) ?: return null, items, o.optString("planSession").ifEmpty { null })
    }

    /** Saves a chat (replacing the older version) and moves it to the top of the list. */
    @Synchronized
    fun save(id: String, title: String, items: List<ChatItem>, planSession: String?): ChatMeta {
        dir.mkdirs()
        val meta = ChatMeta(id, title, System.currentTimeMillis(), items.count { it is ChatItem.User })
        val o = metaJson(meta).put("planSession", planSession ?: "")
            .put("items", JSONArray().apply { items.forEach { put(encode(it)) } })
        write(file(id), o.toString())
        val list = listOrEmpty().filter { it.id != id } + meta
        writeIndex(list)
        return meta
    }

    @Synchronized
    fun rename(id: String, title: String) {
        val o = try {
            JSONObject(file(id).readText())
        } catch (_: Exception) {
            return
        }
        o.put("title", title)
        write(file(id), o.toString())
        writeIndex(listOrEmpty().map { if (it.id == id) ChatMeta(id, title, it.updated, it.messages) else it })
    }

    @Synchronized
    fun delete(id: String) {
        file(id).delete()
        writeIndex(listOrEmpty().filter { it.id != id })
    }

    private fun listOrEmpty(): List<ChatMeta> = try {
        list()
    } catch (_: Exception) {
        emptyList()
    }

    private fun file(id: String) = File(dir, id.filter { it.isLetterOrDigit() || it == '-' } + ".json")

    /** The index is missing or broken: read the list from the chat files themselves. */
    private fun rebuildIndex(): List<ChatMeta> {
        val list = dir.listFiles { f -> f.name.endsWith(".json") && f.name != "index.json" }.orEmpty().mapNotNull {
            try {
                meta(JSONObject(it.readText()))
            } catch (_: Exception) {
                null
            }
        }.sortedByDescending { it.updated }
        if (list.isNotEmpty()) writeIndex(list)
        return list
    }

    private fun writeIndex(list: List<ChatMeta>) {
        dir.mkdirs()
        write(index, JSONArray().apply { list.sortedByDescending { it.updated }.forEach { put(metaJson(it)) } }.toString())
    }

    /** Writes next to the target first, so a crash never leaves half a file behind. */
    private fun write(target: File, text: String) {
        val tmp = File(target.path + ".tmp")
        tmp.writeText(text)
        if (!tmp.renameTo(target)) {
            target.delete()
            tmp.renameTo(target)
        }
    }

    private fun metaJson(m: ChatMeta) =
        JSONObject().put("id", m.id).put("title", m.title).put("updated", m.updated).put("messages", m.messages)

    private fun meta(o: JSONObject): ChatMeta? {
        val id = o.optString("id").ifEmpty { return null }
        return ChatMeta(id, o.optString("title").ifEmpty { "Chat" }, o.optLong("updated"), o.optInt("messages"))
    }

    companion object {
        private const val MAX_OUTPUT = 4000
        private const val MAX_DIFF = 200

        fun encode(item: ChatItem): JSONObject = when (item) {
            is ChatItem.User -> JSONObject().put("t", "user").put("text", item.text)
                .put("images", JSONArray().apply { item.images.forEach { put(jpeg(it)) } })
            is ChatItem.Assistant -> JSONObject().put("t", "assistant").put("text", item.text.value)
            is ChatItem.Thinking -> JSONObject().put("t", "thinking").put("text", item.text.value)
            is ChatItem.Tool -> JSONObject().put("t", "tool").put("id", item.id).put("name", item.name)
                .put("summary", item.summary)
                .put("diff", JSONArray().apply { item.diff.take(MAX_DIFF).forEach { put(it.first + it.second) } })
                .put("output", item.output.value?.let { clip(it) } ?: JSONObject.NULL)
                .put("error", item.isError.value)
            is ChatItem.Notice -> JSONObject().put("t", "notice").put("text", item.text).put("error", item.isError)
        }

        fun decode(o: JSONObject): ChatItem? = when (o.optString("t")) {
            "user" -> {
                val imgs = o.optJSONArray("images") ?: JSONArray()
                ChatItem.User(o.optString("text"), (0 until imgs.length()).mapNotNull { bitmap(imgs.optString(it)) })
            }
            "assistant" -> ChatItem.Assistant(mutableStateOf(o.optString("text")))
            "thinking" -> ChatItem.Thinking(mutableStateOf(o.optString("text")))
            "tool" -> {
                val d = o.optJSONArray("diff") ?: JSONArray()
                val diff = (0 until d.length()).map { d.optString(it) }.filter { it.isNotEmpty() }.map { it[0] to it.substring(1) }
                // A tool that was still running when the chat was saved (app closed meanwhile) did not finish.
                val out = if (o.isNull("output")) "(nicht beendet)" else o.optString("output")
                ChatItem.Tool(
                    o.optString("id"), o.optString("name"), o.optString("summary"), diff,
                    mutableStateOf(out), mutableStateOf(o.optBoolean("error") || o.isNull("output")),
                )
            }
            "notice" -> ChatItem.Notice(o.optString("text"), o.optBoolean("error"))
            else -> null
        }

        private fun clip(s: String) = if (s.length <= MAX_OUTPUT) s else s.take(MAX_OUTPUT) + "\n… (gekürzt)"

        private fun jpeg(b: Bitmap): String {
            val out = ByteArrayOutputStream()
            b.compress(Bitmap.CompressFormat.JPEG, 80, out)
            return Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
        }

        private fun bitmap(s: String): Bitmap? = try {
            val bytes = Base64.decode(s, Base64.DEFAULT)
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
        } catch (_: Exception) {
            null
        }
    }
}

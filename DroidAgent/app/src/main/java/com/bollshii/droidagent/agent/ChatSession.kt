package com.bollshii.droidagent.agent

import android.app.Application
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.anthropic.errors.AnthropicIoException
import com.anthropic.errors.AnthropicServiceException
import com.bollshii.droidagent.AppSettings
import com.bollshii.droidagent.voice.SentenceSplitter
import com.bollshii.droidagent.voice.Speaker
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.util.concurrent.Executors

sealed class ChatItem {
    class User(val text: String, val images: List<android.graphics.Bitmap> = emptyList()) : ChatItem()
    class Assistant(val text: MutableState<String> = mutableStateOf("")) : ChatItem()
    class Thinking(val text: MutableState<String> = mutableStateOf("")) : ChatItem()
    class Tool(
        val id: String,
        val name: String,
        val summary: String,
        /** Diff-like preview lines: '+' added, '-' removed, ' ' context. */
        val diff: List<Pair<Char, String>> = emptyList(),
        val output: MutableState<String?> = mutableStateOf(null),
        val isError: MutableState<Boolean> = mutableStateOf(false),
    ) : ChatItem()
    class Notice(val text: String, val isError: Boolean = false) : ChatItem()
}

class ApprovalRequest(
    val toolName: String,
    val summary: String,
    val details: String,
    val result: CompletableDeferred<Boolean>,
)

/**
 * The chat on screen, shared by the chat screen and the voice assistant, so both show the same conversation.
 * Every chat is saved (see [ChatStore]); [openChat] switches to an older one and continues it. Lives as long as
 * the process (see DroidAgentApp).
 */
class ChatSession(private val app: Application) {
    val settings = AppSettings(app)
    val tools = AgentTools(app, settings)
    private val apiEngine = AgentEngine(tools, settings)
    private val planEngine = ClaudeCodeEngine(app, tools, settings)
    /** API key or Claude plan (Claude Code in Termux), as chosen in the settings. */
    private val engine: ChatEngine get() = if (settings.backend == AppSettings.BACKEND_API) apiEngine else planEngine
    private val main = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    private val store = ChatStore(app)
    /** All reads and writes of the chat files, one after the other. */
    private val storeThread = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
    /** The saved chats, newest first. */
    val chats = mutableStateListOf<ChatMeta>()
    /** The chat on screen (saved once it has a message). */
    var chatId by mutableStateOf(newChatId())
        private set
    private var chatTitle: String? = null
    /** An older chat is being loaded. */
    var switching by mutableStateOf(false)
        private set
    /** The API engine's memory of the chats opened in this run (Claude Code keeps its sessions itself). */
    private val apiStates = mutableMapOf<String, Any?>()
    /** The chat the running request belongs to: its output never lands in another chat. */
    @Volatile private var runChat: String? = null

    val items = mutableStateListOf<ChatItem>()
    var busy by mutableStateOf(false)
        private set
    var busySince by mutableLongStateOf(0L)
        private set
    var pendingApproval by mutableStateOf<ApprovalRequest?>(null)
        private set
    var draft by mutableStateOf("")
    /** Images attached to the next request (gallery, camera, shared from another app). */
    val attachments = mutableStateListOf<ImageAttachment>()
    var loadingImages by mutableIntStateOf(0)
        private set

    /** Speech output shared by chat and assistant panel. */
    val speaker = Speaker(app)
    private val splitter = SentenceSplitter { speaker.say(it) }

    /** Speak the current request's answer (it was asked by voice). */
    private var speakTurn = false
    /** Where the current spoken request came from ("chat" / "assist"), to listen again there afterwards. */
    private var voiceSource: String? = null
    private var awaitSpeechEnd = false

    /**
     * Emits the source of a spoken request once its answer has been completely spoken – the screen that
     * asked then listens again (conversation mode, like Gemini).
     */
    val voiceTurnDone = MutableSharedFlow<String>(extraBufferCapacity = 2)

    init {
        speaker.onIdle = {
            if (awaitSpeechEnd && !busy) {
                awaitSpeechEnd = false
                voiceSource?.let { voiceTurnDone.tryEmit(it) }
            }
        }
        // The list of chats and the chat that was open last (unless something was asked meanwhile).
        val startId = chatId
        scope.launch {
            val last = settings.lastChat
            val (list, saved) = try {
                withContext(storeThread) { store.list() to last.takeIf { it.isNotEmpty() }?.let { store.load(it) } }
            } catch (_: Exception) {
                return@launch
            }
            chats.clear()
            chats.addAll(list)
            if (saved != null && chatId == startId && items.isEmpty() && !busy) show(saved)
        }
    }

    private var job: Job? = null

    // Current streaming targets (only touched on the main thread).
    private var currentText: ChatItem.Assistant? = null
    private var currentThinking: ChatItem.Thinking? = null

    private fun ui(block: () -> Unit) {
        main.post(block)
    }

    /** Like [ui], but dropped when another chat is on screen by then (late output of a stopped request). */
    private fun uiChat(block: () -> Unit) {
        val forChat = runChat
        main.post { if (forChat == chatId) block() }
    }

    private val agentUi = object : AgentUi {
        override fun assistantTurnStarted() = uiChat {
            if (speakTurn) splitter.flush()
            currentText = null
            currentThinking = null
        }

        override fun textDelta(text: String) = uiChat {
            val target = currentText ?: ChatItem.Assistant().also { currentText = it; items += it }
            target.text.value += text
            currentThinking = null
            if (speakTurn) splitter.add(text)
        }

        override fun thinkingDelta(text: String) = uiChat {
            val target = currentThinking ?: ChatItem.Thinking().also { currentThinking = it; items += it }
            target.text.value += text
        }

        override fun toolStarted(id: String, name: String, summary: String, input: JSONObject?) = uiChat {
            items += ChatItem.Tool(id, name, summary, if (input != null) tools.diffPreview(name, input) else emptyList())
            if (speakTurn) splitter.flush()
            currentText = null
            currentThinking = null
        }

        override fun toolFinished(id: String, output: String, isError: Boolean) = uiChat {
            items.filterIsInstance<ChatItem.Tool>().lastOrNull { it.id == id }?.let {
                it.output.value = output
                it.isError.value = isError
            }
        }

        override fun notice(text: String) = uiChat { items += ChatItem.Notice(text) }

        override suspend fun approve(name: String, summary: String, details: String): Boolean {
            val req = ApprovalRequest(name, summary, details, CompletableDeferred())
            ui {
                pendingApproval = req
                if (speakTurn) {
                    splitter.flush()
                    speaker.say("Bitte bestätige auf dem Bildschirm: $summary")
                }
            }
            return try {
                req.result.await()
            } finally {
                ui { if (pendingApproval === req) pendingApproval = null }
            }
        }
    }

    fun answerApproval(allow: Boolean, forSession: Boolean = false) {
        val req = pendingApproval ?: return
        if (allow && forSession) engine.approveForSession(req.toolName)
        pendingApproval = null
        req.result.complete(allow)
    }

    /**
     * Sends a request. [voiceFrom] = the screen that recorded it by voice ("chat" / "assist"); the answer is
     * then also spoken (if enabled) and phrased for listening.
     */
    /** Reads the images in the background (scaled for Claude) and attaches them to the next request. */
    fun addImages(uris: List<android.net.Uri>) {
        val free = Images.MAX_PER_MESSAGE - attachments.size - loadingImages
        if (free <= 0) {
            items += ChatItem.Notice("Höchstens ${Images.MAX_PER_MESSAGE} Bilder pro Nachricht.", isError = true)
            return
        }
        if (uris.size > free) items += ChatItem.Notice("Höchstens ${Images.MAX_PER_MESSAGE} Bilder pro Nachricht – nur die ersten $free werden angehängt.")
        uris.take(free).forEach { uri ->
            loadingImages++
            scope.launch {
                try {
                    val img = withContext(Dispatchers.IO) { Images.load(app, uri) }
                    attachments += img
                } catch (e: Exception) {
                    items += ChatItem.Notice(e.message ?: "Bild konnte nicht gelesen werden.", isError = true)
                } finally {
                    loadingImages--
                }
            }
        }
    }

    fun removeAttachment(a: ImageAttachment) {
        attachments.remove(a)
    }

    fun send(text: String = draft, voiceFrom: String? = null) {
        val msg = text.trim()
        if ((msg.isEmpty() && attachments.isEmpty()) || busy || loadingImages > 0) return
        val images = attachments.toList()
        attachments.clear()
        draft = ""
        val eng = engine
        // A chat opened from storage (or begun with the other backend) is new to the engine: send its text along.
        val prior = items.toList()
        val needsContext = prior.any { it is ChatItem.User } && !eng.hasContext()
        items += ChatItem.User(msg, images.map { it.preview })
        busy = true
        busySince = SystemClock.elapsedRealtime()
        runChat = chatId
        saveCurrent()
        stopSpeaking()
        splitter.reset()
        val spoken = voiceFrom != null
        speakTurn = spoken && settings.voiceReply
        voiceSource = voiceFrom
        speaker.rate = settings.speechRate
        job = scope.launch {
            var error: String? = null
            val data = images.map { it.data }
            try {
                try {
                    eng.run(if (needsContext) continuation(prior, msg) else msg, agentUi, spoken, data)
                } catch (e: ClaudeSessionLost) {
                    uiChat { items += ChatItem.Notice("Claude Code kannte den bisherigen Verlauf nicht mehr – er wird mitgeschickt.") }
                    eng.run(continuation(prior, msg), agentUi, spoken, data)
                }
            } catch (e: Exception) {
                // Closing the stream on stop surfaces as an I/O error; report it as a stop.
                if (e is CancellationException || !isActive) uiChat { items += ChatItem.Notice("Unterbrochen.") }
                else {
                    val d = describe(e)
                    error = d
                    uiChat { items += ChatItem.Notice(d, isError = true) }
                }
            } finally {
                ui {
                    busy = false
                    runChat = null
                    saveCurrent()
                    pendingApproval?.result?.complete(false)
                    pendingApproval = null
                    if (speakTurn) {
                        splitter.flush()
                        error?.let { speaker.say("Das hat nicht geklappt. $it") }
                        speakTurn = false
                        // After an error the conversation ends instead of listening again.
                        if (error == null) {
                            if (speaker.speaking) awaitSpeechEnd = true
                            else voiceSource?.let { voiceTurnDone.tryEmit(it) }
                        }
                    }
                }
            }
        }
    }

    fun stopSpeaking() {
        awaitSpeechEnd = false
        speaker.stop()
    }

    fun stop() {
        pendingApproval?.result?.complete(false)
        job?.cancel()
        apiEngine.abortStream()
        planEngine.abortStream()
        speakTurn = false
        stopSpeaking()
    }

    /** Saves the current chat and starts an empty one. */
    fun newChat() {
        stop()
        saveCurrent()
        startEmpty()
        attachments.clear()
    }

    private fun startEmpty() {
        apiEngine.reset()
        planEngine.reset()
        items.clear()
        chatId = newChatId()
        chatTitle = null
        settings.lastChat = ""
    }

    /** Switches to a saved chat; the next request continues it. Not while a request runs. */
    fun openChat(id: String) {
        if (id == chatId || busy || switching) return
        switching = true
        saveCurrent()
        scope.launch {
            val saved = try {
                withContext(storeThread) { store.load(id) }
            } catch (_: Exception) {
                null
            }
            switching = false
            if (busy) return@launch
            if (saved == null) {
                chats.removeAll { it.id == id }
                items += ChatItem.Notice("Dieser Chat ließ sich nicht laden.", isError = true)
                return@launch
            }
            stopSpeaking()
            show(saved)
        }
    }

    private fun show(saved: SavedChat) {
        items.clear()
        items.addAll(saved.items)
        chatId = saved.meta.id
        chatTitle = saved.meta.title
        apiEngine.restoreState(apiStates[saved.meta.id])
        planEngine.restoreState(saved.planSession)
        settings.lastChat = saved.meta.id
    }

    fun deleteChat(id: String) {
        chats.removeAll { it.id == id }
        apiStates.remove(id)
        scope.launch(storeThread) { store.delete(id) }
        if (id == chatId) {
            stop()
            startEmpty()
        }
    }

    fun renameChat(id: String, title: String) {
        val t = title.trim().replace(Regex("\\s+"), " ").take(80)
        if (t.isEmpty()) return
        if (id == chatId) chatTitle = t
        val i = chats.indexOfFirst { it.id == id }
        if (i >= 0) chats[i] = ChatMeta(id, t, chats[i].updated, chats[i].messages)
        scope.launch(storeThread) { store.rename(id, t) }
    }

    /** Saves the chat on screen (not while it has no message yet) and moves it to the top of the list. */
    fun saveCurrent() {
        if (items.none { it is ChatItem.User }) return
        val id = chatId
        val title = chatTitle ?: titleFor(items).also { chatTitle = it }
        val snapshot = items.toList()
        val plan = planEngine.saveState() as? String
        apiStates[id] = apiEngine.saveState()
        settings.lastChat = id
        scope.launch {
            val meta = try {
                withContext(storeThread) { store.save(id, title, snapshot, plan) }
            } catch (_: Exception) {
                return@launch
            }
            chats.removeAll { it.id == id }
            chats.add(0, meta)
        }
    }

    private fun titleFor(list: List<ChatItem>): String {
        val text = list.filterIsInstance<ChatItem.User>().firstOrNull { it.text.isNotBlank() }?.text
            ?.replace(Regex("\\s+"), " ")?.trim()
        if (text.isNullOrEmpty()) {
            return "Bild vom " + java.text.SimpleDateFormat("d.M. HH:mm", java.util.Locale.GERMANY).format(java.util.Date())
        }
        return if (text.length <= 60) text else text.take(57).trimEnd() + "…"
    }

    /** The new message with the chat so far, for an engine that does not know the chat (tool output is left out). */
    private fun continuation(prior: List<ChatItem>, msg: String): String {
        val sb = StringBuilder()
        for (item in prior) when (item) {
            is ChatItem.User -> {
                sb.append("Benutzer: ").append(item.text)
                if (item.images.isNotEmpty()) sb.append(" [").append(item.images.size).append(" Bild(er), nicht mehr verfügbar]")
                sb.append("\n\n")
            }
            is ChatItem.Assistant -> sb.append("DroidAgent: ").append(item.text.value.trim()).append("\n\n")
            is ChatItem.Tool -> sb.append("[Werkzeug ").append(item.name).append(": ").append(item.summary)
                .append(if (item.isError.value) " – Fehler" else "").append("]\n")
            else -> {}
        }
        val history = sb.toString().trim().let { if (it.length > MAX_CONTEXT) "…" + it.takeLast(MAX_CONTEXT) else it }
        return "Dieser Chat wird fortgesetzt. Bisheriger Verlauf zur Orientierung (Werkzeugergebnisse sind nicht mehr " +
            "verfügbar, bei Bedarf neu ermitteln):\n<bisheriger_verlauf>\n$history\n</bisheriger_verlauf>\n\n" +
            "Neue Nachricht des Benutzers:\n$msg"
    }

    companion object {
        private const val MAX_CONTEXT = 20_000

        private fun newChatId() = java.util.UUID.randomUUID().toString()
    }

    private fun describe(e: Exception): String = when (e) {
        is AnthropicServiceException -> when (e.statusCode()) {
            401 -> "API-Key ungültig (401). Bitte in den Einstellungen prüfen."
            403 -> "Zugriff verweigert (403): ${e.message}"
            404 -> "Modell nicht gefunden (404). Anderes Modell in den Einstellungen wählen."
            429 -> "Rate-Limit erreicht (429). Kurz warten und erneut versuchen."
            529, 503 -> "Die API ist gerade überlastet (${e.statusCode()}). Später erneut versuchen."
            else -> "API-Fehler ${e.statusCode()}: ${e.message}"
        }
        is AnthropicIoException -> "Netzwerkfehler: ${e.message}"
        is ClaudeCodeError, is ToolError -> e.message ?: "Unbekannter Fehler."
        is IllegalStateException -> e.message ?: "Unbekannter Fehler."
        else -> "${e.javaClass.simpleName}: ${e.message}"
    }
}

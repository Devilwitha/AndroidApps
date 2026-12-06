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
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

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
 * The one conversation of the app. Shared by the chat screen and the voice assistant, so both show
 * the same history. Lives as long as the process (see DroidAgentApp).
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
    }

    private var job: Job? = null

    // Current streaming targets (only touched on the main thread).
    private var currentText: ChatItem.Assistant? = null
    private var currentThinking: ChatItem.Thinking? = null

    private fun ui(block: () -> Unit) {
        main.post(block)
    }

    private val agentUi = object : AgentUi {
        override fun assistantTurnStarted() = ui {
            if (speakTurn) splitter.flush()
            currentText = null
            currentThinking = null
        }

        override fun textDelta(text: String) = ui {
            val target = currentText ?: ChatItem.Assistant().also { currentText = it; items += it }
            target.text.value += text
            currentThinking = null
            if (speakTurn) splitter.add(text)
        }

        override fun thinkingDelta(text: String) = ui {
            val target = currentThinking ?: ChatItem.Thinking().also { currentThinking = it; items += it }
            target.text.value += text
        }

        override fun toolStarted(id: String, name: String, summary: String, input: JSONObject?) = ui {
            items += ChatItem.Tool(id, name, summary, if (input != null) tools.diffPreview(name, input) else emptyList())
            if (speakTurn) splitter.flush()
            currentText = null
            currentThinking = null
        }

        override fun toolFinished(id: String, output: String, isError: Boolean) = ui {
            items.filterIsInstance<ChatItem.Tool>().lastOrNull { it.id == id }?.let {
                it.output.value = output
                it.isError.value = isError
            }
        }

        override fun notice(text: String) = ui { items += ChatItem.Notice(text) }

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
        items += ChatItem.User(msg, images.map { it.preview })
        busy = true
        busySince = SystemClock.elapsedRealtime()
        stopSpeaking()
        splitter.reset()
        val spoken = voiceFrom != null
        speakTurn = spoken && settings.voiceReply
        voiceSource = voiceFrom
        speaker.rate = settings.speechRate
        job = scope.launch {
            var error: String? = null
            try {
                engine.run(msg, agentUi, spoken, images.map { it.data })
            } catch (e: Exception) {
                // Closing the stream on stop surfaces as an I/O error; report it as a stop.
                if (e is CancellationException || !isActive) ui { items += ChatItem.Notice("Unterbrochen.") }
                else {
                    val d = describe(e)
                    error = d
                    ui { items += ChatItem.Notice(d, isError = true) }
                }
            } finally {
                ui {
                    busy = false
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

    fun newChat() {
        stop()
        apiEngine.reset()
        planEngine.reset()
        items.clear()
        attachments.clear()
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

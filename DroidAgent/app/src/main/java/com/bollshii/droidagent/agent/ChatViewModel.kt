package com.bollshii.droidagent.agent

import android.app.Application
import android.os.Handler
import android.os.Looper
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.anthropic.errors.AnthropicServiceException
import com.anthropic.errors.AnthropicIoException
import com.bollshii.droidagent.AppSettings
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

sealed class ChatItem {
    class User(val text: String) : ChatItem()
    class Assistant(val text: MutableState<String> = mutableStateOf("")) : ChatItem()
    class Thinking(val text: MutableState<String> = mutableStateOf("")) : ChatItem()
    class Tool(
        val id: String,
        val name: String,
        val summary: String,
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

class ChatViewModel(app: Application) : AndroidViewModel(app) {
    val settings = AppSettings(app)
    val tools = AgentTools(app, settings)
    private val engine = AgentEngine(tools, settings)
    private val main = Handler(Looper.getMainLooper())

    val items = mutableStateListOf<ChatItem>()
    var busy by mutableStateOf(false)
        private set
    var pendingApproval by mutableStateOf<ApprovalRequest?>(null)
        private set
    var draft by mutableStateOf("")

    private var job: Job? = null

    // Current streaming targets (only touched on the main thread).
    private var currentText: ChatItem.Assistant? = null
    private var currentThinking: ChatItem.Thinking? = null

    private fun ui(block: () -> Unit) {
        main.post(block)
    }

    private val agentUi = object : AgentUi {
        override fun assistantTurnStarted() = ui {
            currentText = null
            currentThinking = null
        }

        override fun textDelta(text: String) = ui {
            val target = currentText ?: ChatItem.Assistant().also { currentText = it; items += it }
            target.text.value += text
            currentThinking = null
        }

        override fun thinkingDelta(text: String) = ui {
            val target = currentThinking ?: ChatItem.Thinking().also { currentThinking = it; items += it }
            target.text.value += text
        }

        override fun toolStarted(id: String, name: String, summary: String) = ui {
            items += ChatItem.Tool(id, name, summary)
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
            ui { pendingApproval = req }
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

    fun send(text: String = draft) {
        val msg = text.trim()
        if (msg.isEmpty() || busy) return
        draft = ""
        items += ChatItem.User(msg)
        busy = true
        job = viewModelScope.launch {
            try {
                engine.run(msg, agentUi)
            } catch (e: Exception) {
                // Closing the stream on stop surfaces as an I/O error; report it as a stop.
                if (e is CancellationException || !isActive) ui { items += ChatItem.Notice("Gestoppt.") }
                else ui { items += ChatItem.Notice(describe(e), isError = true) }
            } finally {
                ui {
                    busy = false
                    pendingApproval?.result?.complete(false)
                    pendingApproval = null
                }
            }
        }
    }

    fun stop() {
        pendingApproval?.result?.complete(false)
        job?.cancel()
        engine.abortStream()
    }

    fun newChat() {
        stop()
        engine.reset()
        items.clear()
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
        else -> "${e.javaClass.simpleName}: ${e.message}"
    }
}

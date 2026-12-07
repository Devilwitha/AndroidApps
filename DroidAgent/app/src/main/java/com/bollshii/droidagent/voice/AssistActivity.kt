package com.bollshii.droidagent.voice

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.automirrored.filled.VolumeOff
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.bollshii.droidagent.MainActivity
import com.bollshii.droidagent.chatSession
import com.bollshii.droidagent.ui.ApprovalPanel
import com.bollshii.droidagent.ui.BusyLine
import com.bollshii.droidagent.ui.PromptInput
import com.bollshii.droidagent.ui.Term
import com.bollshii.droidagent.ui.TranscriptRow
import kotlinx.coroutines.launch

/**
 * The voice assistant panel. Opens when DroidAgent is the default digital assistant and the user
 * long-presses the home / side key (ACTION_ASSIST), or from the app.
 */
class AssistActivity : ComponentActivity() {
    companion object {
        const val EXTRA_WAKE = "wake"
        /** Command spoken together with the wake word ("Hey Bollshii, mach das Licht an"). */
        const val EXTRA_QUERY = "query"
        private const val SOURCE = "assist"
    }

    private lateinit var input: SpeechInput
    private var listening by mutableStateOf(false)
    private var hint by mutableStateOf<String?>(null)
    private var firstItem = 0
    private var keepSpeaking = false
    private var autoListen = false

    private val micPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) listen() else hint = "Ohne Mikrofon-Berechtigung kannst du hier tippen."
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
        )
        val session = chatSession
        val speaker = session.speaker
        firstItem = session.items.size
        input = SpeechInput(
            this,
            onPartial = { session.draft = it },
            onFinal = { text ->
                hint = null
                session.draft = ""
                session.send(text, voiceFrom = SOURCE)
            },
            onListening = { listening = it },
            // Silence after automatically listening again just ends the conversation quietly.
            onError = { hint = if (autoListen && it.startsWith("Nichts")) null else it },
        )

        // Conversation mode: after the spoken answer, listen again.
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.RESUMED) {
                session.voiceTurnDone.collect { from ->
                    if (from == SOURCE && session.settings.continueConversation) startListening(auto = true)
                }
            }
        }

        setContent {
            val listState = rememberLazyListState()
            val recent = session.items.drop(firstItem).ifEmpty { session.items.takeLast(2) }
            LaunchedEffect(recent.size, session.busy) {
                if (recent.isNotEmpty()) listState.animateScrollToItem(recent.size)
            }
            Box(
                Modifier.fillMaxSize().clickable(remember { MutableInteractionSource() }, null) { finish() },
                contentAlignment = Alignment.BottomCenter,
            ) {
                Column(
                    Modifier.fillMaxWidth()
                        .clickable(remember { MutableInteractionSource() }, null) {}
                        .background(Term.bg, RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp))
                        .navigationBarsPadding().imePadding()
                        .padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Box(Modifier.align(Alignment.CenterHorizontally).size(36.dp, 4.dp).background(Term.border, RoundedCornerShape(2.dp)))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("✻ DroidAgent", style = Term.body.copy(color = Term.accent))
                        Spacer(Modifier.weight(1f))
                        if (speaker.speaking) {
                            IconButton(onClick = { session.stopSpeaking() }) {
                                Icon(Icons.AutoMirrored.Filled.VolumeOff, "Sprechen stoppen", tint = Term.accent)
                            }
                        }
                        IconButton(onClick = {
                            keepSpeaking = true
                            startActivity(Intent(this@AssistActivity, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                            finish()
                        }) { Icon(Icons.AutoMirrored.Filled.OpenInNew, "Im Chat öffnen", tint = Term.dim) }
                        IconButton(onClick = { finish() }) { Icon(Icons.Default.Close, "Schließen", tint = Term.dim) }
                    }
                    if (recent.isEmpty() && !session.busy) {
                        Text(
                            if (!session.settings.ready()) "Zuerst in der App einrichten: Einstellungen → Claude-Anbindung."
                            else "Sag oder tippe, was ich auf deinem Handy erledigen soll.",
                            style = Term.body.copy(color = Term.dim),
                        )
                    }
                    LazyColumn(
                        Modifier.fillMaxWidth().heightIn(max = 380.dp),
                        state = listState,
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        items(recent) { TranscriptRow(it) }
                        if (session.busy) item { BusyLine(session.busySince) }
                    }
                    if (speaker.speaking) {
                        Text(
                            "  🔊 spricht … (tippen zum Stoppen)",
                            style = Term.body.copy(color = Term.accent),
                            modifier = Modifier.clickable { session.stopSpeaking() },
                        )
                    }
                    (hint ?: speaker.problem)?.let { Text(it, style = Term.body.copy(color = Term.dim, fontStyle = FontStyle.Italic)) }
                    val pending = session.pendingApproval
                    if (pending != null) {
                        ApprovalPanel(pending) { allow, forSession -> session.answerApproval(allow, forSession) }
                    } else {
                        PromptInput(
                            value = session.draft,
                            onValueChange = { session.draft = it },
                            busy = session.busy,
                            listening = listening,
                            onSend = { session.send() },
                            onStop = { session.stop() },
                                onMic = { if (listening) { input.stop(); listening = false } else startListening() },
                        )
                    }
                    Spacer(Modifier.width(1.dp))
                }
            }
        }
        handle(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        // Assistant key pressed / wake word said again while open.
        handle(intent)
    }

    /** "Hey Bollshii, <command>" sends the command right away; otherwise start listening. */
    private fun handle(intent: Intent?) {
        val query = intent?.getStringExtra(EXTRA_QUERY)?.trim().orEmpty()
        if (query.isNotEmpty() && !chatSession.busy) {
            input.stop()
            hint = null
            chatSession.send(query, voiceFrom = SOURCE)
        } else {
            startListening()
        }
    }

    override fun onResume() {
        super.onResume()
        Hotword.hold(this) // the panel owns the microphone while it is open
    }

    override fun onPause() {
        Hotword.release(this)
        super.onPause()
    }

    private fun startListening(auto: Boolean = false) {
        if (chatSession.busy) return
        autoListen = auto
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) listen()
        else micPermission.launch(Manifest.permission.RECORD_AUDIO)
    }

    private fun listen() {
        chatSession.stopSpeaking() // talking over the answer interrupts it, like Gemini
        hint = null
        input.start()
    }

    override fun onDestroy() {
        input.stop()
        if (isFinishing && !keepSpeaking) chatSession.stopSpeaking()
        super.onDestroy()
    }
}

package com.bollshii.droidagent

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.core.content.IntentCompat
import com.bollshii.droidagent.agent.RemoteControlService
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Chat
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import android.widget.Toast
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import com.bollshii.droidagent.ui.ChatScreen
import com.bollshii.droidagent.ui.DroidAgentTheme
import com.bollshii.droidagent.ui.EditorScreen
import com.bollshii.droidagent.ui.FilesScreen
import com.bollshii.droidagent.ui.FilesViewModel
import com.bollshii.droidagent.ui.SettingsScreen
import java.io.File

class MainActivity : ComponentActivity() {
    private val chat get() = chatSession
    private val files: FilesViewModel by viewModels()
    /** Counts images shared to DroidAgent: the chat tab is shown for each. */
    private var shared by mutableIntStateOf(0)

    /** Images (and text) shared from another app ("Teilen → An DroidAgent") are attached to the next request. */
    private fun handleShare(intent: Intent?) {
        intent ?: return
        val uris = when (intent.action) {
            Intent.ACTION_SEND -> listOfNotNull(IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java))
            Intent.ACTION_SEND_MULTIPLE -> IntentCompat.getParcelableArrayListExtra(intent, Intent.EXTRA_STREAM, Uri::class.java).orEmpty()
            else -> return
        }
        intent.getStringExtra(Intent.EXTRA_TEXT)?.takeIf { it.isNotBlank() && chat.draft.isBlank() }?.let { chat.draft = it }
        if (uris.isNotEmpty()) chat.addImages(uris)
        shared++
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleShare(intent)
    }

    override fun onResume() {
        super.onResume()
        // Restart background features that Android may have stopped (allowed while the app is in front).
        val s = chat.settings
        if (s.hotwordEnabled && !com.bollshii.droidagent.voice.HotwordService.running) {
            com.bollshii.droidagent.voice.HotwordService.start(this)
        }
        if (s.autoRebootEnabled && s.nextReboot < System.currentTimeMillis()) {
            com.bollshii.droidagent.system.AutoReboot.schedule(this)
        }
        // Remote Control still runs in Termux, but DroidAgent was restarted: make its tools available again.
        if (s.remoteActive && !RemoteControlService.running) RemoteControlService.resume(this)
    }

    override fun onStop() {
        super.onStop()
        // Keep what is on screen, even if Android ends the app in the background (a running answer is saved again when done).
        chat.saveCurrent()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) handleShare(intent)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
        )
        setContent {
            DroidAgentTheme {
                var tab by rememberSaveable { mutableIntStateOf(if (!chat.settings.ready()) 2 else 0) }
                var editing by rememberSaveable { mutableStateOf<String?>(null) }
                var keyVersion by remember { mutableIntStateOf(0) }
                LaunchedEffect(shared) {
                    if (shared > 0) {
                        editing = null
                        tab = 0
                    }
                }

                // Back from the sign-in tab: take over the API key the user copied there.
                val windowInfo = LocalWindowInfo.current
                LaunchedEffect(windowInfo.isWindowFocused) {
                    if (!windowInfo.isWindowFocused || !ApiKeyLogin.awaitingKey) return@LaunchedEffect
                    val key = ApiKeyLogin.takeKeyFromClipboard(this@MainActivity) ?: return@LaunchedEffect
                    chat.settings.apiKey = key
                    keyVersion++
                    Toast.makeText(this@MainActivity, "API-Key übernommen – wird geprüft…", Toast.LENGTH_SHORT).show()
                    val error = ApiKeyLogin.validate(key)
                    Toast.makeText(this@MainActivity, error ?: "Angemeldet ✓ Der API-Key funktioniert.", Toast.LENGTH_LONG).show()
                    if (error == null) tab = 0
                }

                // New version on GitHub? Point to Settings → Update (the button there installs it).
                LaunchedEffect(Unit) {
                    val updater = com.bollshii.update.Updater(this@MainActivity, "droidagent", "DroidAgent.apk")
                    if (!updater.autoCheck) return@LaunchedEffect
                    val r = try {
                        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { updater.latest() }
                    } catch (_: Exception) {
                        null
                    }
                    if (updater.isNewer(r)) {
                        Toast.makeText(this@MainActivity, "DroidAgent ${r?.name} ist verfügbar – Einstellungen → Update", Toast.LENGTH_LONG).show()
                    }
                }

                val editPath = editing
                if (editPath != null) {
                    EditorScreen(File(editPath)) {
                        editing = null
                        files.refresh++
                    }
                    return@DroidAgentTheme
                }

                Scaffold(
                    bottomBar = {
                        NavigationBar {
                            NavigationBarItem(
                                selected = tab == 0, onClick = { tab = 0 },
                                icon = { Icon(Icons.AutoMirrored.Filled.Chat, null) }, label = { Text("Agent") },
                            )
                            NavigationBarItem(
                                selected = tab == 1, onClick = { tab = 1 },
                                icon = { Icon(Icons.Default.Folder, null) }, label = { Text("Dateien") },
                            )
                            NavigationBarItem(
                                selected = tab == 2, onClick = { tab = 2 },
                                icon = { Icon(Icons.Default.Settings, null) }, label = { Text("Einstellungen") },
                            )
                        }
                    },
                ) { padding ->
                    val bottom = PaddingValues(bottom = padding.calculateBottomPadding())
                    Box(Modifier.padding(bottom).consumeWindowInsets(bottom).fillMaxSize()) {
                        when (tab) {
                            0 -> key(keyVersion) { ChatScreen(chat, onOpenSettings = { tab = 2 }) }
                            1 -> FilesScreen(
                                fvm = files,
                                onEdit = { editing = it.path },
                                onAskAgent = { prompt -> chat.draft = prompt; tab = 0 },
                                onSetWorkDir = { chat.settings.workDir = it.path },
                            )
                            else -> key(keyVersion) { SettingsScreen(chat.settings, chat.tools) }
                        }
                    }
                }
            }
        }
    }
}

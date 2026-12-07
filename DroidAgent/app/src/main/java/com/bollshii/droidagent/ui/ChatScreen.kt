package com.bollshii.droidagent.ui

import android.Manifest
import android.content.ActivityNotFoundException
import android.net.Uri
import android.content.pm.PackageManager
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.PhotoCamera
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.launch
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.lifecycle.repeatOnLifecycle
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.bollshii.droidagent.ApiKeyLogin
import com.bollshii.droidagent.AppSettings
import com.bollshii.droidagent.agent.ChatItem
import com.bollshii.droidagent.agent.ChatSession
import com.bollshii.droidagent.agent.Images
import androidx.core.content.FileProvider
import java.io.File
import com.bollshii.droidagent.voice.SpeechInput

private val tips = listOf(
    "Analysiere die letzten Fehler im Systemlog",
    "Wie voll ist mein Speicher und was belegt am meisten Platz?",
    "Zeig mir die neuesten Dateien im Download-Ordner",
    "Erstelle in Documents eine Notiz mit meinen Gerätedaten",
)

@Composable
fun ChatScreen(vm: ChatSession, modifier: Modifier = Modifier, onOpenSettings: () -> Unit = {}) {
    val ctx = LocalContext.current
    val listState = rememberLazyListState()
    var listening by remember { mutableStateOf(false) }
    var micHint by remember { mutableStateOf<String?>(null) }
    var autoListen by remember { mutableStateOf(false) }
    val speech = remember {
        SpeechInput(
            ctx,
            onPartial = { vm.draft = it },
            onFinal = { vm.draft = ""; micHint = null; vm.send(it, voiceFrom = "chat") },
            onListening = { listening = it },
            onError = { micHint = if (autoListen && it.startsWith("Nichts")) null else it },
        )
    }
    DisposableEffect(Unit) { onDispose { speech.stop() } }
    val micPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        if (ok) speech.start() else micHint = "Mikrofon-Berechtigung fehlt."
    }
    // Images: Android's photo picker (no storage permission needed) or the camera app.
    var attachMenu by remember { mutableStateOf(false) }
    val gallery = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(Images.MAX_PER_MESSAGE)) { uris ->
        if (uris.isNotEmpty()) vm.addImages(uris)
    }
    var cameraUri by rememberSaveable { mutableStateOf<Uri?>(null) }
    val camera = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { ok ->
        val uri = cameraUri
        if (ok && uri != null) vm.addImages(listOf(uri))
    }
    fun takePhoto() {
        val dir = File(ctx.cacheDir, "camera").apply { mkdirs() }
        dir.listFiles()?.filter { it.lastModified() < System.currentTimeMillis() - 24 * 3600_000L }?.forEach { it.delete() }
        val uri = FileProvider.getUriForFile(ctx, ctx.packageName + ".files", File(dir, "foto-${System.currentTimeMillis()}.jpg"))
        cameraUri = uri
        try {
            camera.launch(uri)
        } catch (_: ActivityNotFoundException) {
            micHint = "Keine Kamera-App gefunden."
        }
    }
    // Conversation mode: after a spoken answer, listen again (only while this screen is in front).
    val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(Unit) {
        lifecycle.repeatOnLifecycle(androidx.lifecycle.Lifecycle.State.RESUMED) {
            vm.voiceTurnDone.collect { from ->
                if (from == "chat" && vm.settings.continueConversation &&
                    ctx.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
                ) {
                    micHint = null
                    autoListen = true
                    speech.start()
                }
            }
        }
    }

    val last = vm.items.lastOrNull()
    val lastLen = when (last) {
        is ChatItem.Assistant -> last.text.value.length
        is ChatItem.Thinking -> last.text.value.length
        is ChatItem.Tool -> if (last.output.value == null) 0 else 1
        else -> 0
    }
    LaunchedEffect(vm.items.size, lastLen, vm.busy) {
        listState.animateScrollToItem(vm.items.size + 1)
    }

    // Saved chats in a side panel (menu button or swipe from the left while it is open).
    val drawer = rememberDrawerState(DrawerValue.Closed)
    val drawerScope = rememberCoroutineScope()
    BackHandler(enabled = drawer.isOpen) { drawerScope.launch { drawer.close() } }
    ModalNavigationDrawer(
        drawerState = drawer,
        gesturesEnabled = drawer.isOpen,
        drawerContent = { ChatList(vm, onClose = { drawerScope.launch { drawer.close() } }) },
        modifier = modifier,
    ) {
    Column(Modifier.fillMaxSize().background(Term.bg).statusBarsPadding().imePadding()) {
        Row(Modifier.fillMaxWidth().padding(start = 2.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = { drawerScope.launch { drawer.open() } }) { Icon(Icons.Default.Menu, "Chats", tint = Term.dim) }
            Text(
                buildAnnotatedString {
                    withStyle(SpanStyle(color = Term.accent)) { append("✻ ") }
                    withStyle(SpanStyle(fontWeight = FontWeight.Bold)) { append("DroidAgent") }
                    withStyle(SpanStyle(color = Term.dim)) { append("  " + vm.settings.model) }
                },
                style = Term.body,
                modifier = Modifier.weight(1f),
            )
            IconButton(onClick = { vm.newChat() }) { Icon(Icons.Default.Add, "Neuer Chat", tint = Term.dim) }
        }

        LazyColumn(
            state = listState,
            modifier = Modifier.weight(1f).fillMaxWidth(),
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            item { Welcome(vm, onTip = { vm.send(it) }, onLogin = { if (vm.settings.backend == AppSettings.BACKEND_API) ApiKeyLogin.open(ctx) else onOpenSettings() }) }
            items(vm.items) { TranscriptRow(it) }
            item {
                if (vm.busy) BusyLine(vm.busySince) else Spacer(Modifier.size(1.dp))
            }
        }

        Column(Modifier.padding(horizontal = 10.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            val pending = vm.pendingApproval
            if (pending != null) {
                ApprovalPanel(pending) { allow, forSession -> vm.answerApproval(allow, forSession) }
            } else {
                if (vm.attachments.isNotEmpty() || vm.loadingImages > 0) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        ImageStrip(vm.attachments.map { it.preview }, size = 64.dp, onRemove = { i ->
                            vm.attachments.getOrNull(i)?.let { vm.removeAttachment(it) }
                        })
                        if (vm.loadingImages > 0) Text("Bild wird vorbereitet…", style = Term.body.copy(color = Term.dim, fontSize = 12.sp))
                    }
                }
                Box {
                    PromptInput(
                        value = vm.draft,
                        onValueChange = { vm.draft = it },
                        busy = vm.busy,
                        listening = listening,
                        onSend = { vm.send() },
                        onStop = { vm.stop() },
                        placeholder = if (vm.attachments.isNotEmpty()) "Frage zum Bild (optional)…" else "Aufgabe beschreiben…",
                        onAttach = { attachMenu = true },
                        canSend = (vm.draft.isNotBlank() || vm.attachments.isNotEmpty()) && vm.loadingImages == 0,
                        onMic = {
                            if (listening) {
                                speech.stop(); listening = false
                            } else if (ctx.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
                                vm.stopSpeaking(); micHint = null; autoListen = false; speech.start()
                            } else {
                                micPermission.launch(Manifest.permission.RECORD_AUDIO)
                            }
                        },
                    )
                    DropdownMenu(expanded = attachMenu, onDismissRequest = { attachMenu = false }) {
                        DropdownMenuItem(
                            text = { Text("Bilder aus der Galerie") },
                            leadingIcon = { Icon(Icons.Default.Image, null) },
                            onClick = {
                                attachMenu = false
                                gallery.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                            },
                        )
                        DropdownMenuItem(
                            text = { Text("Foto aufnehmen") },
                            leadingIcon = { Icon(Icons.Default.PhotoCamera, null) },
                            onClick = {
                                attachMenu = false
                                takePhoto()
                            },
                        )
                    }
                }
            }
            if (vm.speaker.speaking) {
                Text(
                    "  🔊 spricht … (tippen zum Stoppen)",
                    style = Term.body.copy(color = Term.accent, fontSize = 11.sp),
                    modifier = Modifier.clickable { vm.stopSpeaking() },
                )
            } else {
                Text(
                    micHint ?: if (vm.settings.askBeforeChanges) "  » fragt vor Änderungen · 🎤 Spracheingabe"
                    else "  »» automatischer Modus – handelt ohne Nachfrage · 🎤",
                    style = Term.body.copy(color = Term.dim, fontSize = 11.sp),
                )
            }
        }
    }
    }
}

@Composable
private fun Welcome(vm: ChatSession, onTip: (String) -> Unit, onLogin: () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Column(
            Modifier.fillMaxWidth().border(1.dp, Term.accent, RoundedCornerShape(6.dp)).padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                buildAnnotatedString {
                    withStyle(SpanStyle(color = Term.accent)) { append("✻ ") }
                    append("Willkommen bei ")
                    withStyle(SpanStyle(fontWeight = FontWeight.Bold)) { append("DroidAgent") }
                    append("!")
                },
                style = Term.body,
            )
            Spacer(Modifier.size(2.dp))
            Text("  Dein Agent direkt auf dem Handy.", style = Term.body.copy(color = Term.dim, fontStyle = androidx.compose.ui.text.font.FontStyle.Italic))
            Text("  cwd: ${vm.settings.workDir}", style = Term.body.copy(color = Term.dim, fontSize = 12.sp))
            if (vm.settings.useRoot) Text("  root: aktiv", style = Term.body.copy(color = Term.dim, fontSize = 12.sp))
        }
        if (!vm.settings.ready()) {
            Text(
                if (vm.settings.backend == AppSettings.BACKEND_API) "  ⎿  Nicht angemeldet. Tippe hier, um dich mit deinem Claude-Konto anzumelden."
                else "  ⎿  Claude Code ist noch nicht eingerichtet. Tippe hier, um es mit deinem Claude-Abo einzurichten.",
                style = Term.body.copy(color = Term.accent),
                modifier = Modifier.clickable(onClick = onLogin),
            )
        }
        if (vm.items.isEmpty()) {
            Text("Tipps zum Start:", style = Term.body.copy(color = Term.dim))
            tips.forEachIndexed { i, tip ->
                Text(
                    "${i + 1}. $tip",
                    style = Term.body.copy(color = Term.text.copy(alpha = 0.8f)),
                    modifier = Modifier.fillMaxWidth().clickable { onTip(tip) }.padding(vertical = 2.dp),
                )
            }
        }
    }
}

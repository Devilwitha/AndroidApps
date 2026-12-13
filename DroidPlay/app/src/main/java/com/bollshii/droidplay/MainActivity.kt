package com.bollshii.droidplay

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Environment
import android.provider.DocumentsContract
import android.provider.Settings
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.SportsEsports
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.bollshii.update.UpdatePanel
import com.bollshii.update.Updater
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if (savedInstanceState == null) handlePlay(intent)
        setContent { PlayTheme { App() } }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handlePlay(intent)
    }

    /** Extra "play" (path) starts a game right away, optionally with "core" – used by the CI test. */
    private fun handlePlay(intent: Intent?) {
        val path = intent?.getStringExtra("play") ?: return
        val file = File(path)
        val external = Library.systemFor(file)?.external
        if (external != null) {
            val ok = external.launch(this, Game(file, Library.systemFor(file)!!))
            android.util.Log.i("DroidPlay", if (ok) "An ${external.label} übergeben: ${file.name}" else "${external.label}-App fehlt: ${file.name}")
            if (!ok) Toast.makeText(this, "Für dieses Spiel braucht es die ${external.label}-App.", Toast.LENGTH_LONG).show()
            return
        }
        val game = Intent(this, GameActivity::class.java).putExtra(GameActivity.EXTRA_PATH, path)
        intent.getStringExtra("core")?.let { game.putExtra(GameActivity.EXTRA_CORE, it) }
        startActivity(game)
    }
}

/**
 * Starts [game]: in DroidPlay, or for GameCube/Wii in the Dolphin app. False if that app is missing
 * (the caller offers to install it).
 */
fun play(ctx: android.content.Context, game: Game): Boolean {
    val external = game.system.external
    if (external != null) {
        if (!external.launch(ctx, game)) return false
        PlaySettings(ctx).addRecent(game.path)
        return true
    }
    ctx.startActivity(Intent(ctx, GameActivity::class.java).putExtra(GameActivity.EXTRA_PATH, game.path))
    return true
}

/** Path of a folder picked with the system picker (internal storage or SD card); null if it has none. */
private fun treeToPath(uri: Uri): String? {
    val id = DocumentsContract.getTreeDocumentId(uri) // "primary:Games/ROMs" or "1A2B-3C4D:ROMs"
    val volume = id.substringBefore(':')
    val rel = id.substringAfter(':', "")
    val base = if (volume.equals("primary", true)) Environment.getExternalStorageDirectory().absolutePath else "/storage/$volume"
    return if (rel.isEmpty()) base else "$base/$rel"
}

@Composable
private fun App() {
    val ctx = LocalContext.current
    val settings = remember { PlaySettings(ctx) }
    var tab by rememberSaveable { mutableIntStateOf(0) }
    var hasStorage by remember { mutableStateOf(Environment.isExternalStorageManager()) }
    var folder by remember { mutableStateOf(settings.romFolder) }
    var games by remember { mutableStateOf<List<Game>>(emptyList()) }
    var scanning by remember { mutableStateOf(false) }
    var refresh by remember { mutableIntStateOf(0) }
    var recent by remember { mutableStateOf(settings.recent) }
    var missingApp by remember { mutableStateOf<ExternalApp?>(null) }

    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        val now = Environment.isExternalStorageManager()
        if (now != hasStorage) hasStorage = now
        recent = settings.recent
    }
    LaunchedEffect(hasStorage, folder, refresh) {
        if (!hasStorage) return@LaunchedEffect
        scanning = true
        val dir = File(folder)
        withContext(Dispatchers.IO) { if (dir.absolutePath == Dirs.defaultRoms.absolutePath) dir.mkdirs() }
        games = Library.scan(dir)
        scanning = false
    }
    // New version on GitHub? Point to the settings (the button there installs it).
    LaunchedEffect(Unit) {
        val updater = Updater(ctx, "droidplay", "DroidPlay.apk")
        if (!updater.autoCheck) return@LaunchedEffect
        val r = try {
            withContext(Dispatchers.IO) { updater.latest() }
        } catch (_: Exception) {
            null
        }
        if (updater.isNewer(r)) Toast.makeText(ctx, "DroidPlay ${r?.name} ist verfügbar – Einstellungen → Update", Toast.LENGTH_LONG).show()
    }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        val path = uri?.let { treeToPath(it) } ?: return@rememberLauncherForActivityResult
        settings.romFolder = path
        folder = path
    }

    Scaffold(
        bottomBar = {
            NavigationBar {
                NavigationBarItem(tab == 0, { tab = 0 }, { Icon(Icons.Default.SportsEsports, null) }, label = { Text("Spiele") })
                NavigationBarItem(tab == 1, { tab = 1 }, { Icon(Icons.Default.Settings, null) }, label = { Text("Einstellungen") })
            }
        },
    ) { padding ->
        Box(Modifier.padding(padding).fillMaxSize()) {
            if (tab == 0) {
                LibraryScreen(
                    hasStorage = hasStorage,
                    folder = folder,
                    games = games,
                    recent = recent,
                    scanning = scanning,
                    onAllow = {
                        ctx.startActivity(
                            Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:${ctx.packageName}"))
                        )
                    },
                    onPickFolder = { picker.launch(null) },
                    onRefresh = { refresh++ },
                    onPlay = { g ->
                        if (!play(ctx, g)) missingApp = g.system.external
                        recent = settings.recent
                    },
                )
            } else {
                SettingsScreen(settings, folder, onPickFolder = { picker.launch(null) }, onInstallApp = { missingApp = it })
            }
        }
    }
    missingApp?.let { app -> ExternalAppDialog(app, onClose = { missingApp = null }) }
}

/**
 * Offers to install [app] (GameCube/Wii: Dolphin): DroidPlay downloads the official APK from dolphin-emu.org and
 * opens Android's installer; alternatively the Play Store.
 */
@Composable
private fun ExternalAppDialog(app: ExternalApp, onClose: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var status by remember { mutableStateOf<String?>(null) }
    var progress by remember { mutableStateOf<Float?>(null) }
    val installed = remember { app.installedVersion(ctx) }
    AlertDialog(
        onDismissRequest = { if (progress == null) onClose() },
        title = { Text(if (installed == null) "${app.label}-App installieren" else "${app.label}-App aktualisieren") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    "GameCube- und Wii-Spiele startet DroidPlay in der Dolphin-App, dem bekanntesten GameCube/Wii-Emulator " +
                        "(Open Source). DroidPlay lädt die offizielle APK von dolphin-emu.org (etwa 20 MB) und öffnet die Installation." +
                        (installed?.let { "\nInstalliert ist Version $it." } ?: ""),
                    style = MaterialTheme.typography.bodySmall,
                )
                progress?.let { p -> LinearProgressIndicator(progress = { p }, modifier = Modifier.fillMaxWidth()) }
                status?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            }
        },
        confirmButton = {
            Button(enabled = progress == null, onClick = {
                progress = 0f
                status = "Suche die neueste Version …"
                scope.launch {
                    try {
                        val r = DolphinDownload.latest()
                        status = "Lade Dolphin ${r.version} …"
                        val apk = DolphinDownload.download(ctx, r) { p -> progress = p }
                        DolphinDownload.install(ctx, apk)
                        onClose()
                    } catch (e: Exception) {
                        progress = null
                        status = (e.message ?: "Download fehlgeschlagen") + " – alternativ über den Play Store."
                    }
                }
            }) { Text("Installieren") }
        },
        dismissButton = {
            Row {
                TextButton(enabled = progress == null, onClick = { app.openStore(ctx); onClose() }) { Text("Play Store") }
                TextButton(enabled = progress == null, onClick = onClose) { Text("Abbrechen") }
            }
        },
    )
}

@Composable
private fun SystemBadge(system: GameSystem) {
    Box(
        Modifier.size(width = 46.dp, height = 30.dp).background(Color(system.color), RoundedCornerShape(8.dp)),
        contentAlignment = Alignment.Center,
    ) { Text(system.short, color = Color.White, fontWeight = FontWeight.Bold, fontSize = 13.sp) }
}

@Composable
private fun LibraryScreen(
    hasStorage: Boolean,
    folder: String,
    games: List<Game>,
    recent: List<String>,
    scanning: Boolean,
    onAllow: () -> Unit,
    onPickFolder: () -> Unit,
    onRefresh: () -> Unit,
    onPlay: (Game) -> Unit,
) {
    var filter by rememberSaveable { mutableStateOf<String?>(null) }
    var query by rememberSaveable { mutableStateOf("") }
    val shown = games.filter { g ->
        (filter == null || g.system.name == filter) && (query.isBlank() || g.name.contains(query.trim(), ignoreCase = true))
    }
    val recentGames = if (filter == null && query.isBlank()) recent.mapNotNull { p -> games.firstOrNull { it.path == p } }.take(4) else emptyList()

    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("DroidPlay", style = MaterialTheme.typography.headlineSmall, modifier = Modifier.weight(1f))
                IconButton(onClick = onRefresh, enabled = hasStorage && !scanning) { Icon(Icons.Default.Refresh, "Neu suchen") }
            }
            Text("Game Boy, Game Boy Color, Advance, DS, 3DS · GameCube und Wii mit Dolphin", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (!hasStorage) {
            item {
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("Zugriff auf deine Spiele", fontWeight = FontWeight.Bold)
                        Text(
                            "DroidPlay liest deine Spiele direkt aus dem Speicher (auch große 3DS-Dateien ohne Kopie) und legt " +
                                "Spielstände im Ordner DroidPlay ab. Dafür braucht es „Zugriff auf alle Dateien“.",
                            style = MaterialTheme.typography.bodySmall,
                        )
                        Button(onClick = onAllow) { Text("Zugriff erlauben") }
                    }
                }
            }
            return@LazyColumn
        }
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "Ordner: ${folder.removePrefix(Dirs.storage.absolutePath).ifEmpty { "/" }}",
                    style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f),
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
                TextButton(onClick = onPickFolder) { Text("Ändern") }
            }
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                FilterChip(filter == null, { filter = null }, label = { Text("Alle ${games.size}") })
                GameSystem.entries.forEach { s ->
                    val n = games.count { it.system == s }
                    FilterChip(filter == s.name, { filter = if (filter == s.name) null else s.name }, label = { Text("${s.short} $n") }, enabled = n > 0)
                }
            }
            if (games.size > 8) {
                OutlinedTextField(query, { query = it }, label = { Text("Suchen") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            }
            if (scanning) LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 4.dp))
        }
        if (!scanning && games.isEmpty()) {
            item {
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text("Noch keine Spiele gefunden", fontWeight = FontWeight.Bold)
                        Text(
                            "Kopiere Sicherungen deiner eigenen Spiele in den Ordner oben (Unterordner gehen auch):\n" +
                                "• Game Boy / Color: .gb, .gbc\n• Game Boy Advance: .gba\n• DS: .nds\n" +
                                "• 3DS: .3ds, .cci, .cxi, .3dsx (entschlüsselt)\n" +
                                "• GameCube und Wii: .iso, .rvz, .gcz, .wia, .ciso, .gcm, .wbfs, .wad, .dol (startet in der Dolphin-App)\n" +
                                "GB-, GBA- und DS-Spiele dürfen auch als .zip gepackt sein.",
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                }
            }
        }
        if (recentGames.isNotEmpty()) {
            item { Text("Zuletzt gespielt", style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(top = 8.dp)) }
            items(recentGames, key = { "r" + it.path }) { GameRow(it, folder, onPlay) }
            item { Text("Alle Spiele", style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(top = 8.dp)) }
        }
        items(shown, key = { it.path }) { GameRow(it, folder, onPlay) }
    }
}

@Composable
private fun GameRow(game: Game, folder: String, onPlay: (Game) -> Unit) {
    Row(
        Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surface, RoundedCornerShape(12.dp))
            .clickable { onPlay(game) }.padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        SystemBadge(game.system)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(game.name, maxLines = 2, overflow = TextOverflow.Ellipsis)
            val sub = game.file.parentFile?.absolutePath?.removePrefix(folder)?.trimStart('/')?.takeIf { it.isNotEmpty() }
            Text(
                listOfNotNull(sub, formatSize(game.file.length())).joinToString(" · "),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun Section(title: String, content: @Composable () -> Unit) {
    Text(title, style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = 12.dp))
    content()
    HorizontalDivider(Modifier.padding(top = 8.dp))
}

@Composable
private fun SettingsScreen(settings: PlaySettings, folder: String, onPickFolder: () -> Unit, onInstallApp: (ExternalApp) -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val downloading = remember { mutableStateMapOf<String, Float>() }
    var version by remember { mutableIntStateOf(0) } // redraw after changes to the core files
    var opacity by remember { mutableStateOf(settings.padOpacity) }
    var scale by remember { mutableStateOf(settings.padScale) }
    var haptics by remember { mutableStateOf(settings.haptics) }
    var autoResume by remember { mutableStateOf(settings.autoResume) }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text("Einstellungen", style = MaterialTheme.typography.headlineSmall)

        Section("Emulatoren (libretro-Kerne)") {
            Text(
                "Die Emulatoren werden beim ersten Spiel eines Systems vom libretro-Server geladen (Gerät: ${CoreStore.abi}). " +
                    "Hier wählst du den Kern pro System, lädst ihn vorab oder aktualisierst ihn.",
                style = MaterialTheme.typography.bodySmall,
            )
            key(version) {
                GameSystem.entries.filter { it.cores.isNotEmpty() }.forEach { system ->
                    Text(system.label, fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 8.dp))
                    var selected by remember { mutableStateOf(settings.coreFor(system).id) }
                    system.cores.forEach { core ->
                        val available = CoreStore.available(core)
                        val installed = CoreStore.installed(ctx, core)
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            RadioButton(selected == core.id, onClick = { settings.setCore(system, core); selected = core.id }, enabled = available)
                            Column(Modifier.weight(1f)) {
                                Text(core.name)
                                Text(
                                    when {
                                        !available -> "nicht für dieses Gerät"
                                        installed -> "geladen · ${CoreStore.sizeMb(ctx, core)} · ${core.note}"
                                        else -> core.note
                                    },
                                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                downloading[core.id]?.let { p -> LinearProgressIndicator(progress = { p }, modifier = Modifier.fillMaxWidth().padding(top = 4.dp)) }
                            }
                            if (available && core.id !in downloading) {
                                TextButton(onClick = {
                                    downloading[core.id] = 0f
                                    scope.launch {
                                        try {
                                            CoreStore.download(ctx, core) { p -> downloading[core.id] = p }
                                            Toast.makeText(ctx, "${core.name} ist bereit", Toast.LENGTH_SHORT).show()
                                        } catch (e: Exception) {
                                            Toast.makeText(ctx, e.message ?: "Download fehlgeschlagen", Toast.LENGTH_LONG).show()
                                        }
                                        downloading.remove(core.id)
                                        version++
                                    }
                                }) { Text(if (installed) "Neu laden" else "Laden") }
                                if (installed) TextButton(onClick = { CoreStore.delete(ctx, core); version++ }) { Text("Löschen") }
                            }
                        }
                    }
                }
            }
        }

        Section("GameCube und Wii") {
            val app = ExternalApp.DOLPHIN
            val installed = remember(version) { app.installedVersion(ctx) }
            LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { version++ } // back from the installer
            Text(
                if (installed != null) "Dolphin-App $installed ist installiert." else "Die Dolphin-App ist noch nicht installiert.",
                fontWeight = FontWeight.Bold,
            )
            Text(
                "DroidPlay zeigt GameCube- und Wii-Spiele in der Bibliothek und startet sie in der Dolphin-App, dem bekanntesten " +
                    "GameCube/Wii-Emulator (Open Source, dolphin-emu.org). Steuerung, Grafik und Spielstände stellst du dort ein. " +
                    "Dolphin braucht ein schnelles Handy.",
                style = MaterialTheme.typography.bodySmall,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { onInstallApp(app) }) { Text(if (installed != null) "Neueste Version laden" else "Installieren") }
                TextButton(onClick = { app.openStore(ctx) }) { Text("Play Store") }
            }
        }

        Section("Steuerung") {
            Text("Transparenz der Tasten", style = MaterialTheme.typography.bodyMedium)
            Slider(opacity, { opacity = it; settings.padOpacity = it }, valueRange = 0.2f..1f)
            Text("Größe der Tasten", style = MaterialTheme.typography.bodyMedium)
            Slider(scale, { scale = it; settings.padScale = it }, valueRange = 0.7f..1.4f)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Vibration bei Tastendruck", modifier = Modifier.weight(1f))
                Switch(haptics, { haptics = it; settings.haptics = it })
            }
            Text(
                "Controller (Bluetooth/USB) funktionieren direkt; sobald einer benutzt wird, verschwinden die Tasten auf dem Bildschirm. " +
                    "Beim DS und 3DS tippst du direkt auf den unteren Bildschirm.",
                style = MaterialTheme.typography.bodySmall,
            )
        }

        Section("Spielstände") {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Beim Verlassen speichern und dort weiterspielen (GB, GBA, DS)", modifier = Modifier.weight(1f))
                Switch(autoResume, { autoResume = it; settings.autoResume = it })
            }
            Text(
                "Speicherstände der Spiele liegen in ${Dirs.root.absolutePath}/saves, Schnellspeicher-Plätze in …/states. " +
                    "Im Spiel öffnet die Taste ❚❚ (oder Zurück) das Menü mit Speichern, Laden, Vorspulen und Neustart.",
                style = MaterialTheme.typography.bodySmall,
            )
        }

        Section("Ordner") {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Spiele: $folder", style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                OutlinedButton(onClick = onPickFolder) { Text("Ändern") }
            }
            Text(
                "BIOS- und Firmware-Dateien sind nicht nötig. Wer eigene Dumps nutzen möchte, legt sie in " +
                    "${Dirs.root.absolutePath}/system (DS: bios7.bin, bios9.bin, firmware.bin · GBA: gba_bios.bin).",
                style = MaterialTheme.typography.bodySmall,
            )
        }

        Section("Update") {
            UpdatePanel(remember { Updater(ctx, "droidplay", "DroidPlay.apk") })
        }

        Section("Lizenzen") {
            Text(
                "DroidPlay nutzt LibretroDroid (GPL-3.0, Filippo Scognamiglio) und lädt libretro-Kerne: " +
                    Cores.all.joinToString(", ") { "${it.name} (${it.license})" } +
                    ". Deshalb steht DroidPlay selbst unter der GPL-3.0. Es enthält keine Spiele, BIOS-Dateien oder Schlüssel; " +
                    "spiele nur Sicherungen von Spielen, die du besitzt.",
                style = MaterialTheme.typography.bodySmall,
            )
        }
        Spacer(Modifier.height(24.dp))
    }
}

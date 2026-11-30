package com.bollshii.droidagent.ui

import android.app.Application
import android.content.ActivityNotFoundException
import android.content.Intent
import android.webkit.MimeTypeMap
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.InsertDriveFile
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import androidx.lifecycle.AndroidViewModel
import com.bollshii.droidagent.AppSettings
import com.bollshii.droidagent.agent.AgentTools
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class FilesViewModel(app: Application) : AndroidViewModel(app) {
    var dir by mutableStateOf(File(AppSettings(app).workDir))
    var showHidden by mutableStateOf(false)
    var clip by mutableStateOf<File?>(null)
    var clipIsCut by mutableStateOf(false)
    var refresh by mutableIntStateOf(0)
}

private enum class DialogKind { NEW_FILE, NEW_FOLDER, RENAME, DELETE, INFO }

@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun FilesScreen(
    fvm: FilesViewModel,
    onEdit: (File) -> Unit,
    onAskAgent: (String) -> Unit,
    onSetWorkDir: (File) -> Unit,
    modifier: Modifier = Modifier,
) {
    val ctx = LocalContext.current
    var entries by remember { mutableStateOf<List<File>?>(emptyList()) }
    var menuFor by remember { mutableStateOf<File?>(null) }
    var topMenu by remember { mutableStateOf(false) }
    var dialog by remember { mutableStateOf<Pair<DialogKind, File?>?>(null) }
    val fmt = remember { SimpleDateFormat("dd.MM.yyyy HH:mm", Locale.GERMANY) }

    fun toast(s: String) = Toast.makeText(ctx, s, Toast.LENGTH_SHORT).show()

    LaunchedEffect(fvm.dir, fvm.showHidden, fvm.refresh) {
        entries = fvm.dir.listFiles()
            ?.filter { fvm.showHidden || !it.name.startsWith(".") }
            ?.sortedWith(compareBy<File>({ !it.isDirectory }, { it.name.lowercase() }))
    }

    val parent = fvm.dir.parentFile
    BackHandler(enabled = parent != null && fvm.dir.path != "/") { fvm.dir = parent!! }

    fun openExternal(f: File) {
        try {
            val uri = FileProvider.getUriForFile(ctx, ctx.packageName + ".files", f)
            val mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(f.extension.lowercase()) ?: "*/*"
            val intent = Intent(Intent.ACTION_VIEW).setDataAndType(uri, mime)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
            ctx.startActivity(Intent.createChooser(intent, "Öffnen mit"))
        } catch (e: ActivityNotFoundException) {
            toast("Keine App zum Öffnen gefunden")
        } catch (e: Exception) {
            toast("Fehler: ${e.message}")
        }
    }

    fun share(f: File) {
        try {
            val uri = FileProvider.getUriForFile(ctx, ctx.packageName + ".files", f)
            val intent = Intent(Intent.ACTION_SEND).setType("*/*").putExtra(Intent.EXTRA_STREAM, uri)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            ctx.startActivity(Intent.createChooser(intent, "Teilen"))
        } catch (e: Exception) {
            toast("Fehler: ${e.message}")
        }
    }

    fun open(f: File) {
        if (f.isDirectory) fvm.dir = f
        else if (isTextLike(f)) onEdit(f)
        else openExternal(f)
    }

    fun paste() {
        val src = fvm.clip ?: return
        var dst = File(fvm.dir, src.name)
        if (dst.exists()) dst = File(fvm.dir, "${src.nameWithoutExtension} (Kopie)${if (src.extension.isNotEmpty()) "." + src.extension else ""}")
        try {
            if (fvm.clipIsCut) {
                if (!src.renameTo(dst)) {
                    src.copyRecursively(dst); src.deleteRecursively()
                }
                fvm.clip = null
            } else {
                src.copyRecursively(dst)
            }
            toast("Eingefügt: ${dst.name}")
        } catch (e: Exception) {
            toast("Fehler: ${e.message}")
        }
        fvm.refresh++
    }

    Scaffold(
        modifier = modifier,
        topBar = {
            TopAppBar(
                navigationIcon = {
                    IconButton(onClick = { parent?.let { fvm.dir = it } }, enabled = parent != null) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, "Hoch")
                    }
                },
                title = {
                    Column {
                        Text(fvm.dir.name.ifEmpty { "/" }, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(fvm.dir.path, style = MaterialTheme.typography.labelSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                },
                actions = {
                    if (fvm.clip != null) IconButton(onClick = { paste() }) { Icon(Icons.Default.ContentPaste, "Einfügen") }
                    IconButton(onClick = { fvm.dir = File(AppSettings.STORAGE_ROOT) }) { Icon(Icons.Default.Home, "Interner Speicher") }
                    IconButton(onClick = { fvm.refresh++ }) { Icon(Icons.Default.Refresh, "Aktualisieren") }
                    Box {
                        IconButton(onClick = { topMenu = true }) { Icon(Icons.Default.MoreVert, "Menü") }
                        DropdownMenu(expanded = topMenu, onDismissRequest = { topMenu = false }) {
                            DropdownMenuItem(
                                text = { Text(if (fvm.showHidden) "Versteckte ausblenden" else "Versteckte anzeigen") },
                                onClick = { fvm.showHidden = !fvm.showHidden; topMenu = false },
                            )
                            DropdownMenuItem(text = { Text("Neue Datei") }, onClick = { dialog = DialogKind.NEW_FILE to null; topMenu = false })
                            DropdownMenuItem(text = { Text("Neuer Ordner") }, onClick = { dialog = DialogKind.NEW_FOLDER to null; topMenu = false })
                            DropdownMenuItem(
                                text = { Text("Als Arbeitsordner des Agenten setzen") },
                                onClick = { onSetWorkDir(fvm.dir); toast("Arbeitsordner gesetzt"); topMenu = false },
                            )
                            DropdownMenuItem(
                                text = { Text("Agent: diesen Ordner analysieren") },
                                onClick = { onAskAgent("Analysiere den Ordner ${fvm.dir.path}: "); topMenu = false },
                            )
                            DropdownMenuItem(text = { Text("Gehe zu /") }, onClick = { fvm.dir = File("/"); topMenu = false })
                        }
                    }
                },
            )
        },
        floatingActionButton = {
            FloatingActionButton(onClick = { dialog = DialogKind.NEW_FILE to null }) { Icon(Icons.Default.Add, "Neu") }
        },
    ) { padding ->
        val list = entries
        if (list == null) {
            Column(Modifier.padding(padding).padding(24.dp)) {
                Text("Kein Zugriff auf diesen Ordner.", style = MaterialTheme.typography.titleMedium)
                Spacer(Modifier.size(8.dp))
                Text("Erteile in den Einstellungen 'Zugriff auf alle Dateien' oder lass den Agenten den Ordner mit Root lesen.")
                TextButton(onClick = { onAskAgent("Zeige mir den Inhalt von ${fvm.dir.path}") }) { Text("Agent fragen") }
            }
        } else {
            LazyColumn(Modifier.padding(padding).fillMaxSize()) {
                if (list.isEmpty()) item { Text("Leerer Ordner", Modifier.padding(24.dp)) }
                items(list, key = { it.path }) { f ->
                    Box {
                        Row(
                            Modifier.fillMaxWidth()
                                .combinedClickable(onClick = { open(f) }, onLongClick = { menuFor = f })
                                .padding(horizontal = 16.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(
                                if (f.isDirectory) Icons.Default.Folder else Icons.AutoMirrored.Filled.InsertDriveFile,
                                null,
                                tint = if (f.isDirectory) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Spacer(Modifier.width(16.dp))
                            Column(Modifier.weight(1f)) {
                                Text(f.name, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(
                                    fmt.format(Date(f.lastModified())) + if (f.isFile) "  ·  " + AgentTools.human(f.length()) else "",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                        DropdownMenu(expanded = menuFor == f, onDismissRequest = { menuFor = null }) {
                            @Composable
                            fun act(label: String, block: () -> Unit) =
                                DropdownMenuItem(text = { Text(label) }, onClick = { menuFor = null; block() })
                            if (f.isFile) {
                                act("Als Text bearbeiten") { onEdit(f) }
                                act("Öffnen mit…") { openExternal(f) }
                                act("Teilen") { share(f) }
                            }
                            act("Agent fragen") { onAskAgent("Schau dir ${f.path} an und ") }
                            act("Umbenennen") { dialog = DialogKind.RENAME to f }
                            act("Kopieren") { fvm.clip = f; fvm.clipIsCut = false; toast("Kopiert – im Zielordner einfügen") }
                            act("Ausschneiden") { fvm.clip = f; fvm.clipIsCut = true; toast("Ausgeschnitten – im Zielordner einfügen") }
                            act("Eigenschaften") { dialog = DialogKind.INFO to f }
                            act("Löschen") { dialog = DialogKind.DELETE to f }
                        }
                    }
                    HorizontalDivider()
                }
            }
        }
    }

    dialog?.let { (kind, target) ->
        var name by remember(dialog) { mutableStateOf(if (kind == DialogKind.RENAME) target?.name ?: "" else "") }
        val close = { dialog = null }
        when (kind) {
            DialogKind.NEW_FILE, DialogKind.NEW_FOLDER, DialogKind.RENAME -> AlertDialog(
                onDismissRequest = close,
                title = {
                    Text(
                        when (kind) {
                            DialogKind.NEW_FILE -> "Neue Datei"
                            DialogKind.NEW_FOLDER -> "Neuer Ordner"
                            else -> "Umbenennen"
                        }
                    )
                },
                text = { OutlinedTextField(value = name, onValueChange = { name = it }, singleLine = true, label = { Text("Name") }) },
                confirmButton = {
                    TextButton(onClick = {
                        val n = name.trim()
                        if (n.isNotEmpty() && !n.contains('/')) {
                            val ok = try {
                                when (kind) {
                                    DialogKind.NEW_FILE -> File(fvm.dir, n).createNewFile()
                                    DialogKind.NEW_FOLDER -> File(fvm.dir, n).mkdirs()
                                    else -> target!!.renameTo(File(target.parentFile, n))
                                }
                            } catch (e: Exception) {
                                false
                            }
                            if (!ok) toast("Fehlgeschlagen (existiert bereits oder keine Berechtigung)")
                            else if (kind == DialogKind.NEW_FILE) onEdit(File(fvm.dir, n))
                            fvm.refresh++
                        }
                        close()
                    }) { Text("OK") }
                },
                dismissButton = { TextButton(onClick = close) { Text("Abbrechen") } },
            )

            DialogKind.DELETE -> AlertDialog(
                onDismissRequest = close,
                title = { Text("Löschen?") },
                text = { Text("${target?.path} wird endgültig gelöscht${if (target?.isDirectory == true) " (mit allem Inhalt)" else ""}.") },
                confirmButton = {
                    TextButton(onClick = {
                        val ok = target?.deleteRecursively() == true
                        if (!ok) toast("Löschen fehlgeschlagen")
                        fvm.refresh++
                        close()
                    }) { Text("Löschen") }
                },
                dismissButton = { TextButton(onClick = close) { Text("Abbrechen") } },
            )

            DialogKind.INFO -> AlertDialog(
                onDismissRequest = close,
                title = { Text(target?.name ?: "") },
                text = {
                    val f = target!!
                    val size = if (f.isDirectory) "${f.list()?.size ?: "?"} Einträge" else AgentTools.human(f.length()) + " (${f.length()} Bytes)"
                    Text(
                        "Pfad: ${f.path}\nGröße: $size\nGeändert: ${fmt.format(Date(f.lastModified()))}\n" +
                            "Lesen: ${f.canRead()}  Schreiben: ${f.canWrite()}  Ausführen: ${f.canExecute()}"
                    )
                },
                confirmButton = { TextButton(onClick = close) { Text("OK") } },
            )
        }
    }
}

private val textExtensions = setOf(
    "txt", "md", "log", "json", "xml", "html", "htm", "css", "js", "ts", "kt", "kts", "java", "py", "sh", "bat",
    "c", "cpp", "h", "hpp", "cs", "go", "rs", "rb", "php", "yml", "yaml", "toml", "ini", "cfg", "conf", "prop",
    "properties", "csv", "tsv", "sql", "gradle", "svg", "srt", "env", "gitignore", "",
)

fun isTextLike(f: File): Boolean = f.extension.lowercase() in textExtensions && f.length() < 5_000_000

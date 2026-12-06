package com.bollshii.droidagent.ui

import android.graphics.Bitmap
import android.os.SystemClock
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.Image
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.AttachFile
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.bollshii.droidagent.agent.ApprovalRequest
import com.bollshii.droidagent.agent.ChatItem
import kotlinx.coroutines.delay

/** Colors of the terminal-style chat. */
object Term {
    val bg = Color(0xFF1A1918)
    val surface = Color(0xFF262523)
    val text = Color(0xFFE7E5E2)
    val dim = Color(0xFF8C8782)
    val accent = Color(0xFFD97757)
    val green = Color(0xFF8CC265)
    val red = Color(0xFFE5534B)
    val code = Color(0xFFB3A4F6)
    val border = Color(0xFF4A4744)
    val addBg = Color(0xFF1E3A24)
    val delBg = Color(0xFF4A1E1E)
    val mono = FontFamily.Monospace
    val body = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 13.sp, lineHeight = 19.sp, color = text)
}

// ---------------------------------------------------------------- markdown

private sealed interface MdBlock {
    class Para(val text: AnnotatedString) : MdBlock
    class Code(val text: String) : MdBlock
}

private val inlineRegex = Regex("""`([^`]+)`|\*\*([^*]+)\*\*|(?<![*\w])\*([^*\n]+)\*(?!\*)|\[([^\]]+)]\(([^)]+)\)""")

private fun inline(line: String, base: SpanStyle? = null): AnnotatedString = buildAnnotatedString {
    if (base != null) pushStyle(base)
    var last = 0
    for (m in inlineRegex.findAll(line)) {
        append(line.substring(last, m.range.first))
        val (code, bold, italic, linkText) = m.destructured
        when {
            code.isNotEmpty() -> withStyle(SpanStyle(color = Term.code)) { append(code) }
            bold.isNotEmpty() -> withStyle(SpanStyle(fontWeight = FontWeight.Bold)) { append(bold) }
            italic.isNotEmpty() -> withStyle(SpanStyle(fontStyle = FontStyle.Italic)) { append(italic) }
            linkText.isNotEmpty() -> withStyle(SpanStyle(color = Term.code, textDecoration = TextDecoration.Underline)) { append(linkText) }
        }
        last = m.range.last + 1
    }
    append(line.substring(last))
    if (base != null) pop()
}

private fun parseMarkdown(text: String): List<MdBlock> {
    val blocks = mutableListOf<MdBlock>()
    val para = mutableListOf<AnnotatedString>()
    fun flush() {
        if (para.isNotEmpty()) {
            blocks += MdBlock.Para(buildAnnotatedString {
                para.forEachIndexed { i, l -> if (i > 0) append('\n'); append(l) }
            })
            para.clear()
        }
    }
    val lines = text.lines()
    var i = 0
    while (i < lines.size) {
        val line = lines[i]
        val trimmed = line.trimStart()
        when {
            trimmed.startsWith("```") -> {
                flush()
                val code = StringBuilder()
                i++
                while (i < lines.size && !lines[i].trimStart().startsWith("```")) {
                    if (code.isNotEmpty()) code.append('\n')
                    code.append(lines[i]); i++
                }
                blocks += MdBlock.Code(code.toString())
            }
            trimmed.startsWith("#") -> {
                val h = trimmed.trimStart('#').trim()
                para += inline(h, SpanStyle(fontWeight = FontWeight.Bold))
            }
            Regex("^[-*+] ").containsMatchIn(trimmed) -> {
                val indent = " ".repeat(line.length - trimmed.length)
                para += buildAnnotatedString { append("$indent• "); append(inline(trimmed.drop(2))) }
            }
            trimmed.startsWith("> ") -> para += inline("▎ " + trimmed.drop(2), SpanStyle(color = Term.dim))
            else -> para += inline(line)
        }
        i++
    }
    flush()
    return blocks
}

@Composable
fun Markdown(text: String, modifier: Modifier = Modifier) {
    val blocks = remember(text) { parseMarkdown(text) }
    Column(modifier, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        blocks.forEach { b ->
            when (b) {
                is MdBlock.Para -> Text(b.text, style = Term.body)
                is MdBlock.Code -> Box(
                    Modifier.fillMaxWidth().background(Term.surface, RoundedCornerShape(4.dp))
                        .horizontalScroll(rememberScrollState()).padding(8.dp)
                ) { Text(b.text, style = Term.body.copy(fontSize = 12.sp)) }
            }
        }
    }
}

// ---------------------------------------------------------------- transcript rows

private val toolNames = mapOf(
    "list_directory" to "List", "read_file" to "Read", "write_file" to "Write", "edit_file" to "Update",
    "create_directory" to "Mkdir", "delete_path" to "Delete", "move_path" to "Move", "copy_path" to "Copy",
    "search_files" to "Search", "file_info" to "Stat", "run_shell" to "Bash", "read_logcat" to "Logcat",
    "device_info" to "Device", "list_apps" to "Apps", "launch_app" to "Launch", "open_intent" to "Intent",
    "device_control" to "Control", "http_request" to "Fetch",
)

fun toolDisplayName(name: String) = toolNames[name] ?: name

@Composable
fun TranscriptRow(item: ChatItem) {
    when (item) {
        is ChatItem.User -> Column(
            Modifier.fillMaxWidth().background(Term.surface, RoundedCornerShape(4.dp)).padding(8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            if (item.images.isNotEmpty()) ImageStrip(item.images, size = 96.dp)
            if (item.text.isNotEmpty() || item.images.isEmpty()) SelectionContainer {
                Text(
                    buildAnnotatedString {
                        withStyle(SpanStyle(color = Term.dim)) { append("> ") }
                        append(item.text)
                    },
                    style = Term.body.copy(color = Term.text.copy(alpha = 0.85f)),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }

        is ChatItem.Assistant -> Row(Modifier.fillMaxWidth()) {
            Text("⏺", style = Term.body, modifier = Modifier.width(20.dp))
            SelectionContainer { Markdown(item.text.value) }
        }

        is ChatItem.Thinking -> {
            var open by remember { mutableStateOf(false) }
            Text(
                if (open && item.text.value.isNotBlank()) "✻ " + item.text.value else "✻ Denkt nach…",
                style = Term.body.copy(color = Term.dim, fontStyle = FontStyle.Italic, fontSize = 12.sp),
                modifier = Modifier.fillMaxWidth().clickable { open = !open }.animateContentSize(),
            )
        }

        is ChatItem.Tool -> ToolBlock(item)

        is ChatItem.Notice -> Text(
            "  ⎿  " + item.text,
            style = Term.body.copy(color = if (item.isError) Term.red else Term.dim, fontSize = 12.sp),
        )
    }
}

@Composable
private fun ToolBlock(item: ChatItem.Tool) {
    var open by remember { mutableStateOf(false) }
    val output = item.output.value
    val running = output == null
    val blink = rememberInfiniteTransition(label = "blink")
    val alpha by blink.animateFloat(0.25f, 1f, infiniteRepeatable(tween(500), RepeatMode.Reverse), label = "a")
    val dotColor = when {
        running -> Term.dim.copy(alpha = alpha)
        item.isError.value -> Term.red
        else -> Term.green
    }
    Column(Modifier.fillMaxWidth().clickable { open = !open }.animateContentSize()) {
        Row {
            Text("⏺", style = Term.body.copy(color = dotColor), modifier = Modifier.width(20.dp))
            Text(
                buildAnnotatedString {
                    withStyle(SpanStyle(fontWeight = FontWeight.Bold)) { append(toolDisplayName(item.name)) }
                    if (item.summary.isNotBlank()) {
                        append("(")
                        append(if (open || item.summary.length <= 80) item.summary else item.summary.take(80) + "…")
                        append(")")
                    }
                },
                style = Term.body,
            )
        }
        val diff = if (open) item.diff else item.diff.take(8)
        diff.forEach { (kind, text) ->
            Text(
                "     " + (if (kind == ' ') "  " else "$kind ") + text,
                style = Term.body.copy(fontSize = 12.sp, color = if (kind == ' ') Term.dim else Term.text),
                modifier = Modifier.fillMaxWidth().background(
                    when (kind) {
                        '+' -> Term.addBg
                        '-' -> Term.delBg
                        else -> Color.Transparent
                    }
                ),
                maxLines = 1,
            )
        }
        if (running) {
            Text("  ⎿  läuft…", style = Term.body.copy(color = Term.dim, fontSize = 12.sp))
        } else {
            val lines = output!!.trimEnd().lines()
            val shown = if (open) lines.take(400) else lines.take(3)
            val color = if (item.isError.value) Term.red else Term.dim
            SelectionContainer {
                Column(Modifier.horizontalScroll(rememberScrollState())) {
                    shown.forEachIndexed { i, l ->
                        Text(
                            (if (i == 0) "  ⎿  " else "     ") + l,
                            style = Term.body.copy(color = color, fontSize = 12.sp),
                            softWrap = open,
                        )
                    }
                }
            }
            if (lines.size > shown.size) {
                Text(
                    "     … +${lines.size - shown.size} Zeilen (tippen zum ${if (open) "Einklappen" else "Erweitern"})",
                    style = Term.body.copy(color = Term.dim, fontSize = 12.sp),
                )
            }
        }
    }
}

/** A row of image thumbnails; tapping one shows it large. [onRemove] adds a remove button to each. */
@Composable
fun ImageStrip(images: List<Bitmap>, size: Dp, onRemove: ((Int) -> Unit)? = null) {
    var shown by remember { mutableStateOf<Bitmap?>(null) }
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        images.forEachIndexed { i, bmp ->
            Box {
                Image(
                    bmp.asImageBitmap(), "Bild ${i + 1}",
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.size(size).clip(RoundedCornerShape(4.dp)).border(1.dp, Term.border, RoundedCornerShape(4.dp))
                        .clickable { shown = bmp },
                )
                if (onRemove != null) {
                    Text(
                        "✕",
                        style = Term.body.copy(fontSize = 12.sp, color = Term.text),
                        modifier = Modifier.align(Alignment.TopEnd).padding(2.dp)
                            .background(Term.bg.copy(alpha = 0.8f), RoundedCornerShape(10.dp))
                            .clickable { onRemove(i) }.padding(horizontal = 6.dp, vertical = 1.dp),
                    )
                }
            }
        }
    }
    shown?.let { bmp ->
        Dialog(onDismissRequest = { shown = null }) {
            Image(
                bmp.asImageBitmap(), "Bild",
                contentScale = ContentScale.Fit,
                modifier = Modifier.fillMaxWidth().clickable { shown = null },
            )
        }
    }
}

// ---------------------------------------------------------------- spinner

private val spinnerFrames = listOf("·", "✢", "✳", "✶", "✻", "✽", "✻", "✶", "✳", "✢")
private val verbs = listOf("Überlegt", "Tüftelt", "Werkelt", "Analysiert", "Grübelt", "Sortiert", "Kombiniert", "Brütet")

@Composable
fun BusyLine(since: Long) {
    var frame by remember { mutableIntStateOf(0) }
    var now by remember { mutableLongStateOf(SystemClock.elapsedRealtime()) }
    val verb = remember(since) { verbs.random() }
    LaunchedEffect(since) {
        while (true) {
            delay(120); frame++; now = SystemClock.elapsedRealtime()
        }
    }
    val secs = ((now - since) / 1000).coerceAtLeast(0)
    Text(
        buildAnnotatedString {
            withStyle(SpanStyle(color = Term.accent)) { append(spinnerFrames[frame % spinnerFrames.size] + " $verb…") }
            withStyle(SpanStyle(color = Term.dim)) { append(" (${secs}s · ■ zum Abbrechen)") }
        },
        style = Term.body,
    )
}

// ---------------------------------------------------------------- approval prompt

private fun approvalTitle(tool: String) = when (tool) {
    "run_shell" -> "Bash-Befehl"
    "write_file" -> "Datei schreiben"
    "edit_file" -> "Datei bearbeiten"
    "delete_path" -> "Löschen"
    "move_path" -> "Verschieben"
    "copy_path" -> "Kopieren"
    "create_directory" -> "Ordner erstellen"
    "device_control" -> "Gerät steuern"
    "http_request" -> "HTTP-Anfrage"
    else -> toolDisplayName(tool)
}

@Composable
fun ApprovalPanel(req: ApprovalRequest, onAnswer: (allow: Boolean, forSession: Boolean) -> Unit) {
    Column(
        Modifier.fillMaxWidth().border(1.dp, Term.accent, RoundedCornerShape(6.dp)).padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(approvalTitle(req.toolName), style = Term.body.copy(fontWeight = FontWeight.Bold, color = Term.accent))
        Text(req.summary, style = Term.body.copy(fontSize = 12.sp), modifier = Modifier.padding(start = 8.dp))
        if (req.details.isNotBlank()) {
            Box(Modifier.heightIn(max = 160.dp).padding(start = 8.dp)) {
                Text(req.details.take(1500), style = Term.body.copy(fontSize = 11.sp, color = Term.dim))
            }
        }
        Spacer(Modifier.size(2.dp))
        Text("Möchtest du fortfahren?", style = Term.body)
        Option("❯ 1. Ja", Term.accent) { onAnswer(true, false) }
        Option("  2. Ja, und in dieser Sitzung für ${toolDisplayName(req.toolName)} nicht mehr fragen", Term.text) { onAnswer(true, true) }
        Option("  3. Nein, und DroidAgent sagt dir, was es stattdessen tun würde", Term.text) { onAnswer(false, false) }
    }
}

@Composable
private fun Option(label: String, color: Color, onClick: () -> Unit) {
    Text(
        label, style = Term.body.copy(color = color),
        modifier = Modifier.fillMaxWidth().clickable(onClick = onClick).padding(vertical = 6.dp),
    )
}

// ---------------------------------------------------------------- prompt input

@Composable
fun PromptInput(
    value: String,
    onValueChange: (String) -> Unit,
    busy: Boolean,
    listening: Boolean,
    onSend: () -> Unit,
    onStop: () -> Unit,
    onMic: (() -> Unit)?,
    modifier: Modifier = Modifier,
    placeholder: String = "Aufgabe beschreiben…",
    /** Shows the attach button (images); null = no attachments here. */
    onAttach: (() -> Unit)? = null,
    canSend: Boolean = value.isNotBlank(),
) {
    Row(
        modifier.fillMaxWidth().border(1.dp, if (listening) Term.accent else Term.border, RoundedCornerShape(6.dp))
            .padding(start = 10.dp, end = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(">", style = Term.body.copy(color = Term.dim))
        Spacer(Modifier.width(8.dp))
        Box(Modifier.weight(1f).padding(vertical = 12.dp)) {
            if (value.isEmpty()) {
                Text(if (listening) "Ich höre zu…" else placeholder, style = Term.body.copy(color = Term.dim))
            }
            BasicTextField(
                value = value,
                onValueChange = onValueChange,
                textStyle = Term.body,
                cursorBrush = SolidColor(Term.accent),
                modifier = Modifier.fillMaxWidth().heightIn(max = 160.dp),
            )
        }
        if (onAttach != null && !busy) {
            IconButton(onClick = onAttach) { Icon(Icons.Default.AttachFile, "Bild anhängen", tint = Term.dim) }
        }
        if (onMic != null && !busy) {
            val pulse = rememberInfiniteTransition(label = "mic")
            val a by pulse.animateFloat(0.4f, 1f, infiniteRepeatable(tween(600), RepeatMode.Reverse), label = "m")
            IconButton(onClick = onMic) {
                Icon(Icons.Default.Mic, "Sprechen", tint = if (listening) Term.accent.copy(alpha = a) else Term.dim)
            }
        }
        if (busy) {
            IconButton(onClick = onStop) { Icon(Icons.Default.Stop, "Stopp", tint = Term.accent) }
        } else {
            IconButton(onClick = onSend, enabled = canSend) {
                Icon(Icons.AutoMirrored.Filled.Send, "Senden", tint = if (canSend) Term.accent else Term.border)
            }
        }
    }
}

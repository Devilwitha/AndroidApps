package com.bollshii.droidagent.ui

import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Error
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.material3.Button
import androidx.compose.ui.platform.LocalContext
import com.bollshii.droidagent.ApiKeyLogin
import com.bollshii.droidagent.agent.ChatItem
import com.bollshii.droidagent.agent.ChatViewModel

private val examples = listOf(
    "Analysiere die letzten Fehler im Systemlog",
    "Wie voll ist mein Speicher und was belegt am meisten Platz?",
    "Zeig mir die neuesten Dateien im Download-Ordner",
    "Erstelle in Documents eine Notiz mit meinen Gerätedaten",
)

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun ChatScreen(vm: ChatViewModel, modifier: Modifier = Modifier) {
    val listState = rememberLazyListState()
    val last = vm.items.lastOrNull()
    val lastLen = when (last) {
        is ChatItem.Assistant -> last.text.value.length
        is ChatItem.Thinking -> last.text.value.length
        is ChatItem.Tool -> if (last.output.value == null) 0 else 1
        else -> 0
    }
    LaunchedEffect(vm.items.size, lastLen) {
        if (vm.items.isNotEmpty()) listState.animateScrollToItem(vm.items.size - 1)
    }

    Scaffold(
        modifier = modifier,
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text("DroidAgent")
                        Text(vm.settings.model, style = MaterialTheme.typography.labelSmall)
                    }
                },
                actions = {
                    IconButton(onClick = { vm.newChat() }) { Icon(Icons.Default.Add, "Neuer Chat") }
                },
            )
        },
    ) { padding ->
        Column(Modifier.padding(padding).fillMaxSize().imePadding()) {
            Box(Modifier.weight(1f).fillMaxWidth()) {
                if (vm.items.isEmpty()) {
                    Column(Modifier.padding(24.dp).align(Alignment.Center)) {
                        Text("Was soll ich auf deinem Handy erledigen?", style = MaterialTheme.typography.titleLarge)
                        Spacer(Modifier.size(16.dp))
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            examples.forEach { ex -> AssistChip(onClick = { vm.send(ex) }, label = { Text(ex) }) }
                        }
                        if (vm.settings.apiKey.isBlank()) {
                            val ctx = LocalContext.current
                            Spacer(Modifier.size(16.dp))
                            Text("Zuerst mit deinem Claude-Konto anmelden, um einen API-Key zu erhalten.")
                            Spacer(Modifier.size(8.dp))
                            Button(onClick = { ApiKeyLogin.open(ctx) }) { Text("Mit Claude-Konto anmelden") }
                        }
                    }
                }
                LazyColumn(
                    state = listState,
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = androidx.compose.foundation.layout.PaddingValues(12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    items(vm.items) { item -> ChatRow(item) }
                    if (vm.busy) item {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                            Spacer(Modifier.width(8.dp))
                            Text("arbeitet…", style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
            }
            Row(Modifier.fillMaxWidth().padding(8.dp), verticalAlignment = Alignment.Bottom) {
                OutlinedTextField(
                    value = vm.draft,
                    onValueChange = { vm.draft = it },
                    modifier = Modifier.weight(1f).heightIn(max = 180.dp),
                    placeholder = { Text("Aufgabe beschreiben…") },
                )
                Spacer(Modifier.width(8.dp))
                if (vm.busy) {
                    FilledIconButton(onClick = { vm.stop() }) { Icon(Icons.Default.Stop, "Stopp") }
                } else {
                    FilledIconButton(onClick = { vm.send() }, enabled = vm.draft.isNotBlank()) {
                        Icon(Icons.AutoMirrored.Filled.Send, "Senden")
                    }
                }
            }
        }
    }

    vm.pendingApproval?.let { req ->
        AlertDialog(
            onDismissRequest = {},
            title = { Text("Aktion erlauben?") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    Text(req.toolName, style = MaterialTheme.typography.labelLarge)
                    Spacer(Modifier.size(4.dp))
                    Text(req.summary, fontFamily = FontFamily.Monospace, fontSize = 13.sp)
                    if (req.details.isNotBlank()) {
                        Spacer(Modifier.size(8.dp))
                        Text(req.details, fontFamily = FontFamily.Monospace, fontSize = 12.sp)
                    }
                    Spacer(Modifier.size(8.dp))
                    TextButton(onClick = { vm.answerApproval(true, forSession = true) }) {
                        Text("Immer erlauben (dieses Tool, bis zum neuen Chat)")
                    }
                }
            },
            confirmButton = { TextButton(onClick = { vm.answerApproval(true) }) { Text("Erlauben") } },
            dismissButton = { TextButton(onClick = { vm.answerApproval(false) }) { Text("Ablehnen") } },
        )
    }
}

@Composable
private fun ChatRow(item: ChatItem) {
    when (item) {
        is ChatItem.User -> Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            Surface(
                color = MaterialTheme.colorScheme.primaryContainer,
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier.widthIn(max = 320.dp),
            ) {
                SelectionContainer { Text(item.text, Modifier.padding(12.dp)) }
            }
        }

        is ChatItem.Assistant -> SelectionContainer {
            Text(item.text.value, Modifier.fillMaxWidth().padding(horizontal = 4.dp))
        }

        is ChatItem.Thinking -> {
            var expanded by remember { mutableStateOf(false) }
            Text(
                item.text.value.ifBlank { "denkt nach…" },
                modifier = Modifier.fillMaxWidth().clickable { expanded = !expanded }.animateContentSize(),
                style = MaterialTheme.typography.bodySmall,
                fontStyle = FontStyle.Italic,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = if (expanded) Int.MAX_VALUE else 2,
                overflow = TextOverflow.Ellipsis,
            )
        }

        is ChatItem.Tool -> ToolCard(item)

        is ChatItem.Notice -> Text(
            item.text,
            style = MaterialTheme.typography.bodySmall,
            color = if (item.isError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.tertiary,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp),
        )
    }
}

@Composable
private fun ToolCard(item: ChatItem.Tool) {
    var expanded by remember { mutableStateOf(false) }
    val output = item.output.value
    Surface(
        color = MaterialTheme.colorScheme.surfaceVariant,
        shape = RoundedCornerShape(10.dp),
        modifier = Modifier.fillMaxWidth().clickable { expanded = !expanded }.animateContentSize(),
    ) {
        Column(Modifier.padding(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                when {
                    output == null -> CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                    item.isError.value -> Icon(Icons.Default.Error, null, Modifier.size(16.dp), tint = MaterialTheme.colorScheme.error)
                    else -> Icon(Icons.Default.CheckCircle, null, Modifier.size(16.dp), tint = MaterialTheme.colorScheme.primary)
                }
                Spacer(Modifier.width(8.dp))
                Icon(Icons.Default.Build, null, Modifier.size(14.dp))
                Spacer(Modifier.width(4.dp))
                Text(item.name, style = MaterialTheme.typography.labelLarge)
            }
            if (item.summary.isNotBlank()) {
                Text(
                    item.summary,
                    fontFamily = FontFamily.Monospace,
                    fontSize = 12.sp,
                    maxLines = if (expanded) 20 else 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (expanded && output != null) {
                Spacer(Modifier.size(6.dp))
                Box(
                    Modifier.fillMaxWidth()
                        .background(MaterialTheme.colorScheme.surface, RoundedCornerShape(6.dp))
                        .heightIn(max = 400.dp)
                        .verticalScroll(rememberScrollState())
                        .horizontalScroll(rememberScrollState())
                        .padding(8.dp)
                ) {
                    SelectionContainer {
                        Text(
                            if (output.length > 8000) output.take(8000) + "\n…" else output,
                            fontFamily = FontFamily.Monospace,
                            fontSize = 11.sp,
                        )
                    }
                }
            }
        }
    }
}

package com.bollshii.droidagent.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.NavigationDrawerItem
import androidx.compose.material3.NavigationDrawerItemDefaults
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.bollshii.droidagent.agent.ChatMeta
import com.bollshii.droidagent.agent.ChatSession
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/** The side panel of the chat screen: start a new chat or switch to, rename and delete saved ones. */
@Composable
fun ChatList(vm: ChatSession, onClose: () -> Unit) {
    var renaming by remember { mutableStateOf<ChatMeta?>(null) }
    var deleting by remember { mutableStateOf<ChatMeta?>(null) }
    val itemColors = NavigationDrawerItemDefaults.colors(
        selectedContainerColor = Term.border,
        unselectedContainerColor = Color.Transparent,
        selectedTextColor = Term.text,
        unselectedTextColor = Term.text,
        selectedIconColor = Term.accent,
        unselectedIconColor = Term.dim,
    )
    ModalDrawerSheet(
        drawerContainerColor = Term.surface,
        drawerContentColor = Term.text,
        modifier = Modifier.width(310.dp).fillMaxHeight(),
    ) {
        Column(Modifier.statusBarsPadding().padding(horizontal = 10.dp, vertical = 8.dp)) {
            Text("Chats", style = Term.body.copy(fontSize = 16.sp), modifier = Modifier.padding(start = 8.dp, top = 4.dp, bottom = 8.dp))
            NavigationDrawerItem(
                label = { Text("Neuer Chat", style = Term.body) },
                icon = { Icon(Icons.Default.Add, null) },
                selected = vm.chats.none { it.id == vm.chatId },
                onClick = { vm.newChat(); onClose() },
                colors = itemColors,
            )
            if (vm.busy) {
                Text(
                    "Antwort läuft – zum Wechseln erst stoppen.",
                    style = Term.body.copy(color = Term.accent, fontSize = 12.sp),
                    modifier = Modifier.padding(8.dp),
                )
            }
            HorizontalDivider(color = Term.border, modifier = Modifier.padding(vertical = 6.dp))
            if (vm.chats.isEmpty()) {
                Text(
                    "Noch keine gespeicherten Chats. Jeder Chat erscheint hier, sobald du etwas fragst.",
                    style = Term.body.copy(color = Term.dim, fontSize = 12.sp),
                    modifier = Modifier.padding(8.dp),
                )
            }
            LazyColumn(contentPadding = PaddingValues(bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                items(vm.chats, key = { it.id }) { chat ->
                    val current = chat.id == vm.chatId
                    var menu by remember { mutableStateOf(false) }
                    NavigationDrawerItem(
                        label = {
                            Column {
                                Text(chat.title, style = Term.body, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                Text(
                                    "${whenText(chat.updated)} · ${chat.messages} ${if (chat.messages == 1) "Nachricht" else "Nachrichten"}",
                                    style = Term.body.copy(color = Term.dim, fontSize = 11.sp),
                                )
                            }
                        },
                        selected = current,
                        onClick = {
                            if (!current && !vm.busy) {
                                vm.openChat(chat.id)
                                onClose()
                            }
                        },
                        badge = {
                            Box {
                                IconButton(onClick = { menu = true }) { Icon(Icons.Default.MoreVert, "Chat-Optionen", tint = Term.dim) }
                                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                                    DropdownMenuItem(
                                        text = { Text("Umbenennen") },
                                        leadingIcon = { Icon(Icons.Default.Edit, null) },
                                        onClick = { menu = false; renaming = chat },
                                    )
                                    DropdownMenuItem(
                                        text = { Text("Löschen") },
                                        leadingIcon = { Icon(Icons.Default.Delete, null) },
                                        onClick = { menu = false; deleting = chat },
                                    )
                                }
                            }
                        },
                        colors = itemColors,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                item { Spacer(Modifier.height(8.dp)) }
            }
        }
    }

    renaming?.let { chat ->
        var name by remember(chat.id) { mutableStateOf(chat.title) }
        AlertDialog(
            onDismissRequest = { renaming = null },
            title = { Text("Chat umbenennen") },
            text = { OutlinedTextField(name, { name = it }, singleLine = true, modifier = Modifier.fillMaxWidth()) },
            confirmButton = {
                TextButton(onClick = { vm.renameChat(chat.id, name); renaming = null }, enabled = name.isNotBlank()) { Text("Speichern") }
            },
            dismissButton = { TextButton(onClick = { renaming = null }) { Text("Abbrechen") } },
        )
    }
    deleting?.let { chat ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text("Chat löschen?") },
            text = { Text("„${chat.title}“ wird endgültig gelöscht.") },
            confirmButton = { TextButton(onClick = { vm.deleteChat(chat.id); deleting = null }) { Text("Löschen") } },
            dismissButton = { TextButton(onClick = { deleting = null }) { Text("Abbrechen") } },
        )
    }
}

/** "14:05" today, "gestern 14:05", otherwise the date. */
private fun whenText(time: Long): String {
    val then = Calendar.getInstance().apply { timeInMillis = time }
    val now = Calendar.getInstance()
    val sameYear = then.get(Calendar.YEAR) == now.get(Calendar.YEAR)
    val day = then.get(Calendar.DAY_OF_YEAR)
    val clock = SimpleDateFormat("HH:mm", Locale.GERMANY).format(Date(time))
    return when {
        sameYear && day == now.get(Calendar.DAY_OF_YEAR) -> clock
        sameYear && day == now.get(Calendar.DAY_OF_YEAR) - 1 -> "gestern $clock"
        sameYear -> SimpleDateFormat("d. MMM HH:mm", Locale.GERMANY).format(Date(time))
        else -> SimpleDateFormat("d. MMM yyyy", Locale.GERMANY).format(Date(time))
    }
}

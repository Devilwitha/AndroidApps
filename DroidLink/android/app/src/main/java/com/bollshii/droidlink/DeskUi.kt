package com.bollshii.droidlink

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** One PC in the list: found in the network, at the server, or known from an earlier pairing. */
private data class DeskEntry(val name: String, val deskId: String, val address: String?, val hubId: String?, val pairing: DeskStore.Pairing?, val lan: Boolean)

private fun lastAddress(ctx: Context) = ctx.getSharedPreferences("desk", Context.MODE_PRIVATE).getString("lastAddress", "") ?: ""
private fun setLastAddress(ctx: Context, a: String) = ctx.getSharedPreferences("desk", Context.MODE_PRIVATE).edit().putString("lastAddress", a).apply()

/** "PC steuern": the PCs to control, a search and connecting by address. */
@Composable
fun DeskCard(refresh: Int) {
    val ctx = LocalContext.current
    var search by remember { mutableIntStateOf(0) }
    var searching by remember { mutableStateOf(false) }
    var lan by remember { mutableStateOf<List<DeskFinder.Lan>>(emptyList()) }
    var hub by remember { mutableStateOf<List<DeskProtocol.HubPc>>(emptyList()) }
    var hubError by remember { mutableStateOf("") }
    var address by remember { mutableStateOf(lastAddress(ctx)) }
    var forgotten by remember { mutableIntStateOf(0) }
    LaunchedEffect(refresh, search) {
        searching = true
        val found = withContext(Dispatchers.IO) { runCatching { DeskFinder.lan(ctx) }.getOrDefault(emptyList()) }
        lan = found
        val h = withContext(Dispatchers.IO) { runCatching { DeskFinder.hub(ctx) } }
        hub = h.getOrDefault(emptyList())
        hubError = h.exceptionOrNull()?.let { it.message ?: it.javaClass.simpleName } ?: ""
        searching = false
    }
    val pairings = remember(refresh, search, forgotten, Desk.state) { DeskStore.all(ctx) }
    val entries = buildList {
        for (l in lan) {
            val f = l.found
            add(DeskEntry(f.name, f.deskId, l.address, hub.firstOrNull { it.deskId == f.deskId }?.hubId, pairings.firstOrNull { it.deskId == f.deskId }, true))
        }
        for (h in hub) if (none { it.deskId == h.deskId }) add(DeskEntry(h.name, h.deskId, null, h.hubId, pairings.firstOrNull { it.deskId == h.deskId }, false))
        for (p in pairings) if (none { it.deskId == p.deskId }) {
            add(DeskEntry(p.name, p.deskId, p.address.ifBlank { null }, p.hubId.ifBlank { null }, p, false))
        }
    }

    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("PC steuern", fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                if (searching) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
            }
            Text(
                "Zeigt einen Windows-PC hier, steuert ihn mit Touch und Tastatur und spielt seinen Ton ab. Am PC: DroidLink.exe → " +
                    "„PC freigeben“. Im WLAN direkt, unterwegs über den Fernzugriff-Server. Beim ersten Mal fragt die App nach der PIN vom PC.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (Desk.running) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(10.dp).background(Color(0xFF4CD07D), CircleShape))
                    Spacer(Modifier.size(8.dp))
                    Text(
                        "${Desk.pcName.ifBlank { Desk.target?.name ?: "PC" }}: " + when (Desk.state) {
                            Desk.State.CONNECTED -> "verbunden" + if (Desk.codec != DeskProtocol.CODEC_OFF) ", Ton läuft" else ""
                            Desk.State.PIN -> "wartet auf die PIN"
                            else -> "verbindet …"
                        },
                        style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f),
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = { DeskActivity.open(ctx, null) }) { Text("Öffnen") }
                    OutlinedButton(onClick = { Desk.disconnect(ctx, DeskStore.lockOnExit(ctx)) }) { Text("Trennen") }
                }
            }
            for (e in entries) {
                Row(
                    Modifier.fillMaxWidth()
                        .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.10f), RoundedCornerShape(10.dp))
                        .clickable {
                            e.address?.let { setLastAddress(ctx, it) }
                            DeskActivity.open(ctx, Desk.Target(e.name, if (e.lan) e.address else e.address.takeIf { e.hubId == null }, e.hubId, e.deskId))
                        }
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(e.name, fontWeight = FontWeight.Medium)
                        Text(
                            listOfNotNull(
                                if (e.lan) "im WLAN (${e.address})" else null,
                                if (e.hubId != null && !e.lan) "über den Fernzugriff-Server" else if (e.hubId != null) "auch über den Server" else null,
                                if (!e.lan && e.hubId == null) "gerade nicht gefunden" + (e.address?.let { " – zuletzt $it" } ?: "") else null,
                                if (e.pairing != null) "gekoppelt" else "PIN nötig",
                            ).joinToString(" · "),
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    if (e.pairing != null && !e.lan && e.hubId == null) TextButton(onClick = {
                        DeskStore.forget(ctx, e.pairing.fp)
                        forgotten++
                    }) { Text("Vergessen") }
                }
            }
            if (entries.isEmpty()) Text(
                if (searching) "Suche PCs im WLAN und am Fernzugriff-Server …"
                else "Kein PC gefunden. Am PC DroidLink.exe → Reiter „PC freigeben“ → „Freigabe starten“, dann hier „Suchen“.",
                style = MaterialTheme.typography.bodySmall, minLines = 2,
            )
            if (hubError.isNotBlank()) Text("Fernzugriff-Server: $hubError", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                OutlinedButton(enabled = !searching, onClick = { search++ }) { Text("Suchen") }
                OutlinedTextField(
                    address, { address = it.trim() }, singleLine = true, modifier = Modifier.weight(1f),
                    label = { Text("Adresse des PCs") }, placeholder = { Text("192.168.1.20") },
                )
            }
            if (address.isNotBlank()) OutlinedButton(onClick = {
                setLastAddress(ctx, address)
                DeskActivity.open(ctx, Desk.Target(address, address = address))
            }) { Text("Mit $address verbinden") }
        }
    }
}

package com.bollshii.droidlink

import android.content.Intent
import android.provider.Settings
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

/** "Nach dem Neustart": the checks of [Restore] with their results; they run by themselves when the app is opened. */
@Composable
fun RestoreCard() {
    val ctx = LocalContext.current
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Nach dem Neustart", fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                if (Restore.running) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
            }
            Text(
                "Prüft beim Öffnen, was ein Neustart des Handys zurücksetzt, und stellt es wieder ein – über das eigene " +
                    "Drahtlose Debugging (das muss an bleiben, ein WLAN ist nötig).",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            for (s in Restore.steps.toList()) StepRow(s)
            if (Restore.summary.isNotBlank()) Text(Restore.summary, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Bold)
            if (Restore.needPair) {
                Text(
                    "Einmal koppeln (kein PC nötig): „Koppeln starten“, dann „Gerät mit Kopplungscode koppeln“ und den Code in der " +
                        "DroidLink-Benachrichtigung eingeben. Danach geht alles hier ohne neues Koppeln, auch nach Neustarts.",
                    style = MaterialTheme.typography.bodySmall,
                )
                OutlinedButton(onClick = {
                    SelfAdb.showPairNotification(ctx)
                    ctx.startActivity(
                        Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS)
                            .putExtra(":settings:fragment_args_key", "toggle_adb_wireless")
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    )
                }) { Text("Koppeln starten") }
            }
            OutlinedButton(enabled = !Restore.running, onClick = { Restore.run(ctx) }) {
                Text(if (Restore.running) "Prüft …" else "Jetzt prüfen")
            }
        }
    }
}

@Composable
private fun StepRow(s: Restore.Step) {
    val (mark, color) = when (s.state) {
        Restore.State.RUN -> "…" to MaterialTheme.colorScheme.primary
        Restore.State.OK -> "✓" to Color(0xFF4CD07D)
        Restore.State.FIXED -> "↻" to Color(0xFF5AA9F0)
        Restore.State.INFO -> "i" to MaterialTheme.colorScheme.onSurfaceVariant
        Restore.State.FAIL -> "✗" to Color(0xFFE5675F)
        Restore.State.SKIP -> "–" to MaterialTheme.colorScheme.onSurfaceVariant
    }
    Row(verticalAlignment = Alignment.Top) {
        Text(mark, color = color, fontWeight = FontWeight.Bold, modifier = Modifier.width(18.dp))
        Spacer(Modifier.size(4.dp))
        Column {
            Text(s.title, style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.Medium)
            if (s.note.isNotBlank()) Text(
                s.note, style = MaterialTheme.typography.bodySmall,
                color = if (s.state == Restore.State.FAIL) Color(0xFFE5675F) else MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

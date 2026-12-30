package com.bollshii.droidlink

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** "Fernzugriff (unterwegs)": ADB over TCP, server address, approval code and PCs asking for access. */
@Composable
fun RemoteCard(refresh: Int) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var server by remember(Remote.settingsVersion) { mutableStateOf(Remote.server(ctx)) }
    var enabled by remember(Remote.settingsVersion) { mutableStateOf(Remote.enabled(ctx)) }
    var pairCode by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var note by remember { mutableStateOf("") }
    var noteOk by remember { mutableStateOf(true) }
    var needPair by remember { mutableStateOf(false) }
    var trusted by remember(refresh) { mutableStateOf(Remote.trusted(ctx)) }
    val pm = ctx.getSystemService(PowerManager::class.java)
    val batteryFree = remember(refresh) { pm.isIgnoringBatteryOptimizations(ctx.packageName) }
    val pin = remember(refresh, Remote.connected) { Remote.pin(ctx) }
    LaunchedEffect(refresh) { Remote.adbTcp = withContext(Dispatchers.IO) { Remote.adbTcpOpen() } }

    val notify = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
    fun askNotifications() {
        if (Build.VERSION.SDK_INT >= 33 && ctx.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            notify.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    /** Runs [block] in the background; its text (or the error) is shown below the buttons. */
    fun work(block: () -> String) {
        busy = true
        note = "Bitte warten …"
        noteOk = true
        scope.launch {
            try {
                note = withContext(Dispatchers.IO) { block() }
                noteOk = true
            } catch (e: SelfAdb.NeedsPairing) {
                needPair = true
                note = "Einmal koppeln nötig – siehe unten."
                noteOk = false
            } catch (e: Exception) {
                note = e.message ?: e.javaClass.simpleName
                noteOk = false
            } finally {
                busy = false
                Remote.adbTcp = withContext(Dispatchers.IO) { Remote.adbTcpOpen() }
                trusted = Remote.trusted(ctx)
            }
        }
    }

    fun openWirelessDebugging() {
        ctx.startActivity(
            Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS)
                .putExtra(":settings:fragment_args_key", "toggle_adb_wireless")
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
    }

    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Fernzugriff (unterwegs)", fontWeight = FontWeight.Bold)
            Text(
                "ADB von überall, ohne gleiches WLAN: Das Handy hält eine Verbindung zu deinem Server (DroidLink.exe auf einem PC, " +
                    "der immer läuft). Dort ist es ein normales ADB-Gerät – für APK und OBB, Logcat, scrcpy und Tests.",
                style = MaterialTheme.typography.bodySmall,
            )

            // ---- 1. ADB over TCP
            StatusLine(
                if (Remote.adbTcp) "ADB über TCP ist an (Port ${Remote.ADB_PORT})" else "ADB über TCP ist aus – nach jedem Neustart des Handys neu nötig",
                Remote.adbTcp,
            )
            if (!Remote.adbTcp) {
                Button(enabled = !busy, onClick = { work { SelfAdb.enableTcp(ctx) } }) { Text("ADB über TCP einschalten") }
                if (!needPair && !trusted) Text(
                    "Beim ersten Mal muss DroidLink einmal mit dem Drahtlosen Debugging gekoppelt werden (WLAN nötig, kein PC). " +
                        "Danach schaltet die App ADB über TCP nach einem Neustart im WLAN selbst wieder ein.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else if (!trusted) {
                Text(
                    "Damit DroidLink ADB über TCP nach einem Neustart (im WLAN) selbst wieder einschaltet, einmal den Schlüssel bestätigen: " +
                        "Android fragt „USB-Debugging zulassen?“ – „Immer zulassen“ tippen.",
                    style = MaterialTheme.typography.bodySmall,
                )
                OutlinedButton(enabled = !busy, onClick = {
                    work { if (SelfAdb.authorize(ctx)) "✓ Bestätigt – DroidLink kann ADB über TCP künftig selbst einschalten." else "Nicht bestätigt." }
                }) { Text("Für Neustarts vorbereiten") }
            }
            if (needPair || !Remote.adbTcp && !trusted) {
                Text("Einmal koppeln", fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 4.dp))
                Text(
                    "1. „Koppeln starten“ tippen – DroidLink zeigt eine Benachrichtigung und öffnet die Entwickleroptionen.\n" +
                        "2. „Drahtloses Debugging“ einschalten, dann „Gerät mit Kopplungscode koppeln“.\n" +
                        "3. Den Dialog offen lassen, Benachrichtigungen herunterziehen und bei DroidLink „Code eingeben“.\n" +
                        "Bei geteiltem Bildschirm geht es auch mit dem Feld hier.",
                    style = MaterialTheme.typography.bodySmall,
                )
                OutlinedButton(enabled = !busy, onClick = {
                    askNotifications()
                    SelfAdb.showPairNotification(ctx)
                    openWirelessDebugging()
                }) { Text("Koppeln starten") }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        pairCode, { pairCode = it.filter(Char::isDigit).take(6) },
                        label = { Text("Kopplungscode") }, singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                        modifier = Modifier.weight(1f),
                    )
                    Button(enabled = !busy && pairCode.length == 6, onClick = {
                        val code = pairCode
                        work { SelfAdb.pairAndEnable(ctx, code).also { needPair = false } }
                    }) { Text("Koppeln") }
                }
            }
            if (note.isNotBlank()) Text(
                note, style = MaterialTheme.typography.bodySmall,
                color = if (noteOk) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.error,
            )

            // ---- 2. server
            OutlinedTextField(
                server, { server = it.trim() },
                label = { Text("Server (Adresse:Port)") }, placeholder = { Text("z. B. 203.0.113.5:${Remote.DEFAULT_PORT}") },
                singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                modifier = Modifier.fillMaxWidth(),
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Fernzugriff an", Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                Switch(enabled, { on ->
                    if (on && server.isBlank()) {
                        note = "Erst die Adresse des Servers eintragen."
                        noteOk = false
                        return@Switch
                    }
                    enabled = on
                    Remote.setEnabled(ctx, on)
                    if (on) {
                        Remote.setServer(ctx, server)
                        askNotifications()
                        RemoteService.start(ctx)
                    } else RemoteService.stop(ctx)
                })
            }
            if (enabled && server != Remote.server(ctx) && server.substringBefore('#') != Remote.server(ctx)) {
                OutlinedButton(onClick = {
                    Remote.setServer(ctx, server)
                    RemoteService.reconnect(ctx)
                }) { Text("Neue Adresse übernehmen") }
            }
            if (enabled) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(10.dp).background(if (Remote.connected) Color(0xFF4CD07D) else Color(0xFFF0B450), CircleShape))
                    Spacer(Modifier.size(8.dp))
                    Text(Remote.status.ifBlank { "Startet …" }, style = MaterialTheme.typography.bodyMedium)
                }
                if (Remote.pendingCode.isNotBlank()) {
                    Text(
                        Remote.pendingCode, fontSize = 34.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace,
                        color = MaterialTheme.colorScheme.primary,
                    )
                    Text(
                        "Diesen Code am Server freigeben: in DroidLink.exe → Fernzugriff → „Code freigeben“ (oder Claude nennen). " +
                            "Das passiert nur einmal.",
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                if (Remote.sessions > 0) Text("${Remote.sessions} ADB-Verbindung(en) aktiv", style = MaterialTheme.typography.bodySmall)
                if (Remote.keyChanged) {
                    Text(
                        "Der Server hat einen anderen Schlüssel als beim ersten Mal. Nur vertrauen, wenn du den Server neu eingerichtet hast.",
                        color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall,
                    )
                    OutlinedButton(onClick = {
                        Remote.setPin(ctx, "")
                        Remote.keyChanged = false
                        RemoteService.reconnect(ctx)
                    }) { Text("Neuem Server-Schlüssel vertrauen") }
                }
            }
            for (a in Remote.asks.toList()) {
                Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.15f))) {
                    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            if (a.desk) "PC „${a.name}“ möchte sich für „PC steuern“ anmelden – Code ${a.code}" else "PC „${a.name}“ möchte zugreifen – Code ${a.code}",
                            fontWeight = FontWeight.Bold,
                        )
                        Text("Nur erlauben, wenn du das gerade selbst machst und der Code am PC derselbe ist.", style = MaterialTheme.typography.bodySmall)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(onClick = { RemoteService.answer(ctx, a.pcId, true) }) { Text("Erlauben") }
                            OutlinedButton(onClick = { RemoteService.answer(ctx, a.pcId, false) }) { Text("Ablehnen") }
                        }
                    }
                }
            }
            if (enabled && !batteryFree) {
                OutlinedButton(onClick = {
                    @Suppress("BatteryLife")
                    ctx.startActivity(
                        Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:${ctx.packageName}"))
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    )
                }) { Text("Akku-Optimierung ausschalten (Verbindung bleibt)") }
            }
            Text(
                "Dieses Handy: Code ${Remote.myCode(ctx)}" + if (pin.isNotBlank()) " · Server-Schlüssel ${Remote.shortFingerprint(pin)}" else "",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun StatusLine(label: String, ok: Boolean) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(if (ok) "✓" else "✗", color = if (ok) Color(0xFF4CD07D) else Color(0xFFE5675F), fontWeight = FontWeight.Bold)
        Spacer(Modifier.size(8.dp))
        Text(label, style = MaterialTheme.typography.bodySmall)
    }
}

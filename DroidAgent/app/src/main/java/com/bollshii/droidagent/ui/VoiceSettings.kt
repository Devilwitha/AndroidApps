package com.bollshii.droidagent.ui

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.size
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.bollshii.droidagent.AppSettings
import com.bollshii.droidagent.agent.Shell
import com.bollshii.droidagent.chatSession
import com.bollshii.droidagent.system.AutoReboot
import com.bollshii.droidagent.voice.HotwordService
import com.bollshii.droidagent.voice.WakeWord
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.concurrent.thread

/** Spoken answers: on/off, conversation mode, speed, test. */
@Composable
fun VoiceReplySettings(settings: AppSettings) {
    val ctx = LocalContext.current
    val speaker = ctx.chatSession.speaker
    var voiceReply by remember { mutableStateOf(settings.voiceReply) }
    var conversation by remember { mutableStateOf(settings.continueConversation) }
    var rate by remember { mutableFloatStateOf(settings.speechRate) }

    SwitchRow(
        "Mit Sprache antworten",
        "Fragst du per Sprache (Assistent, „${WakeWord.PHRASE}“ oder Mikrofon im Chat), antwortet DroidAgent auch gesprochen – wie Gemini.",
        voiceReply,
    ) { voiceReply = it; settings.voiceReply = it }
    SwitchRow(
        "Gespräch fortsetzen",
        "Nach der gesprochenen Antwort hört DroidAgent automatisch wieder zu.",
        conversation,
    ) { conversation = it; settings.continueConversation = it }
    Text("Sprechtempo: ${"%.1f".format(Locale.GERMANY, rate)}×", style = MaterialTheme.typography.bodyMedium)
    Slider(
        value = rate,
        onValueChange = { rate = (it * 10).toInt() / 10f },
        onValueChangeFinished = { settings.speechRate = rate },
        valueRange = 0.5f..2.0f,
    )
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton(onClick = {
            speaker.stop()
            speaker.rate = rate
            speaker.say("Hallo! Ich bin DroidAgent. So klinge ich, wenn ich dir antworte.")
        }) { Text("Stimme testen") }
        OutlinedButton(onClick = {
            try {
                ctx.startActivity(Intent("com.android.settings.TTS_SETTINGS"))
            } catch (_: Exception) {
                Toast.makeText(ctx, "Sprachausgabe-Einstellungen nicht gefunden", Toast.LENGTH_SHORT).show()
            }
        }) { Text("Stimme ändern") }
    }
    speaker.problem?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
}

/** "Hey Bollshii" wake word. */
@Composable
fun HotwordSection(settings: AppSettings, refresh: Int) {
    val ctx = LocalContext.current
    var enabled by remember { mutableStateOf(settings.hotwordEnabled) }
    var screenOff by remember { mutableStateOf(settings.hotwordScreenOff) }
    val overlay = remember(refresh) { Settings.canDrawOverlays(ctx) }
    val batteryFree = remember(refresh) {
        ctx.getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(ctx.packageName)
    }
    val permissions = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
        if (result[Manifest.permission.RECORD_AUDIO] == true ||
            ctx.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        ) {
            settings.hotwordEnabled = true
            enabled = true
            HotwordService.start(ctx)
        } else {
            Toast.makeText(ctx, "Ohne Mikrofon-Berechtigung geht das nicht.", Toast.LENGTH_LONG).show()
        }
    }

    Section("„${WakeWord.PHRASE}“") {
        Text(
            "Wie „Hey Google“: Sag „${WakeWord.PHRASE}“ und das Assistenten-Fenster öffnet sich – oder gleich mit Auftrag, " +
                "z. B. „${WakeWord.PHRASE}, wie voll ist mein Akku?“.",
            style = MaterialTheme.typography.bodySmall,
        )
        SwitchRow("Aktivierungswort", "Hört im Hintergrund auf „${WakeWord.PHRASE}“ (dauerhafte Benachrichtigung).", enabled) { on ->
            if (on) {
                val wanted = mutableListOf(Manifest.permission.RECORD_AUDIO)
                if (Build.VERSION.SDK_INT >= 33) wanted += Manifest.permission.POST_NOTIFICATIONS
                permissions.launch(wanted.toTypedArray())
            } else {
                settings.hotwordEnabled = false
                enabled = false
                HotwordService.stop(ctx)
            }
        }
        SwitchRow("Auch bei ausgeschaltetem Display", "Braucht deutlich mehr Akku.", screenOff) {
            screenOff = it; settings.hotwordScreenOff = it
            if (HotwordService.running) { HotwordService.stop(ctx); HotwordService.start(ctx) }
        }
        StatusRow("Hört gerade zu", HotwordService.running)
        StatusRow("Über anderen Apps einblenden (öffnet den Assistenten direkt)", overlay)
        StatusRow("Vom Akku-Sparen ausgenommen", batteryFree)
        if (!overlay) {
            OutlinedButton(onClick = {
                ctx.startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:" + ctx.packageName)))
            }) { Text("Über anderen Apps einblenden erlauben") }
        }
        if (!batteryFree) {
            OutlinedButton(onClick = {
                try {
                    ctx.startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:" + ctx.packageName)))
                } catch (_: Exception) {
                    ctx.startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
                }
            }) { Text("Vom Akku-Sparen ausnehmen") }
        }
        if (enabled && HotwordService.lastHeard.isNotBlank()) {
            Text("Zuletzt gehört: „${HotwordService.lastHeard}“", style = MaterialTheme.typography.bodySmall)
        }
        Text(
            "Hinweis: Das echte „Hey Google“ läuft auf einem Stromspar-Chip, den nur Systemapps nutzen dürfen. DroidAgent hört über " +
                "die normale (Offline-)Spracherkennung mit – das kostet mehr Akku. Nichts davon wird gespeichert oder verschickt, " +
                "erst nach dem Aktivierungswort geht dein Auftrag an Claude.",
            style = MaterialTheme.typography.bodySmall,
        )
    }
}

/** Restart the phone automatically every N days. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AutoRebootSection(settings: AppSettings, refresh: Int) {
    val ctx = LocalContext.current
    var enabled by remember { mutableStateOf(settings.autoRebootEnabled) }
    var days by remember { mutableStateOf(settings.autoRebootDays) }
    var hour by remember { mutableStateOf(settings.autoRebootHour) }
    var next by remember { mutableLongStateOf(settings.nextReboot) }
    var confirmNow by remember { mutableStateOf(false) }
    val method by produceState<AutoReboot.Method?>(null, refresh) {
        value = withContext(Dispatchers.IO) {
            when {
                AutoReboot.isDeviceOwner(ctx) -> AutoReboot.Method.DEVICE_OWNER
                settings.useRoot && Shell.isRootAvailable() -> AutoReboot.Method.ROOT
                else -> null
            }
        }
    }

    fun apply() {
        AutoReboot.schedule(ctx)
        next = settings.nextReboot
    }

    Section("Automatischer Neustart") {
        SwitchRow("Handy regelmäßig neu starten", "Alle $days Tage um $hour:00 Uhr.", enabled) {
            enabled = it; settings.autoRebootEnabled = it; apply()
        }
        Text("Abstand", style = MaterialTheme.typography.labelLarge)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf(1, 2, 3, 5, 7, 14).forEach { d ->
                FilterChip(selected = days == d, onClick = { days = d; settings.autoRebootDays = d; apply() },
                    label = { Text(if (d == 1) "täglich" else "$d Tage") })
            }
        }
        Text("Uhrzeit", style = MaterialTheme.typography.labelLarge)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf(0, 2, 3, 4, 5, 6).forEach { h ->
                FilterChip(selected = hour == h, onClick = { hour = h; settings.autoRebootHour = h; apply() },
                    label = { Text("$h:00") })
            }
        }
        if (enabled && next > 0) {
            Text(
                "Nächster Neustart: " + SimpleDateFormat("EEE, dd.MM., HH:mm 'Uhr'", Locale.GERMANY).format(Date(next)),
                style = MaterialTheme.typography.bodyMedium,
            )
        }
        Text(
            "Wird das Handy zu dem Zeitpunkt benutzt, wartet der Neustart jeweils 30 Minuten. Nach jedem Neustart zählen die Tage neu.",
            style = MaterialTheme.typography.bodySmall,
        )
        StatusRow(
            when (method) {
                null -> "Neustart-Recht: fehlt (Root oder Geräteinhaber nötig)"
                else -> "Neustart-Recht: ${method!!.label}"
            },
            method != null,
        )
        if (method == null) {
            Text(
                "Android erlaubt normalen Apps keinen Neustart. Möglichkeiten:\n" +
                    "• Gerootet: oben unter „Agent“ „Root verwenden“ einschalten.\n" +
                    "• Samsung (ohne Root, eingebaut): Einstellungen → Gerätewartung → Automatische Optimierung → Automatischer Neustart.\n" +
                    "• Ohne Root per PC: DroidAgent als Geräteinhaber festlegen. Geht nur, wenn auf dem Handy kein Konto (Google, Samsung …) " +
                    "angemeldet ist – sonst lehnt Android das ab:",
                style = MaterialTheme.typography.bodySmall,
            )
            val cmd = "adb shell dpm set-device-owner ${ctx.packageName}/.system.AdminReceiver"
            Text(cmd, fontFamily = FontFamily.Monospace, fontSize = 11.sp)
            TextButton(onClick = {
                ctx.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("adb", cmd))
                Toast.makeText(ctx, "Kopiert", Toast.LENGTH_SHORT).show()
            }) { Text("Befehl kopieren") }
        } else {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { confirmNow = true }) { Text("Jetzt neu starten (Test)") }
                if (method == AutoReboot.Method.DEVICE_OWNER) {
                    @Suppress("DEPRECATION")
                    TextButton(onClick = {
                        ctx.getSystemService(android.app.admin.DevicePolicyManager::class.java).clearDeviceOwnerApp(ctx.packageName)
                        Toast.makeText(ctx, "Geräteinhaber entfernt", Toast.LENGTH_SHORT).show()
                    }) { Text("Geräteinhaber entfernen") }
                }
            }
        }
        Spacer(Modifier.size(2.dp))
    }

    if (confirmNow) {
        AlertDialog(
            onDismissRequest = { confirmNow = false },
            title = { Text("Jetzt neu starten?") },
            text = { Text("Das Handy startet sofort neu. Ungespeicherte Daten in anderen Apps gehen verloren.") },
            confirmButton = {
                TextButton(onClick = {
                    confirmNow = false
                    val app = ctx.applicationContext
                    thread {
                        val error = AutoReboot.rebootNow(app)
                        android.os.Handler(android.os.Looper.getMainLooper()).post {
                            Toast.makeText(app, error, Toast.LENGTH_LONG).show()
                        }
                    }
                }) { Text("Neu starten") }
            },
            dismissButton = { TextButton(onClick = { confirmNow = false }) { Text("Abbrechen") } },
        )
    }
}

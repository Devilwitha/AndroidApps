package com.bollshii.droidagent.ui

import android.app.role.RoleManager
import android.content.pm.PackageManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Card
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.compose.material3.Button
import com.bollshii.droidagent.ApiKeyLogin
import com.bollshii.droidagent.AppSettings
import com.bollshii.droidagent.agent.AgentTools
import com.bollshii.droidagent.agent.Shell
import com.bollshii.update.UpdatePanel
import com.bollshii.update.Updater
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(settings: AppSettings, tools: AgentTools, modifier: Modifier = Modifier) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var backend by remember { mutableStateOf(settings.backend) }
    var model by remember { mutableStateOf(settings.model) }
    var effort by remember { mutableStateOf(settings.effort) }
    var ask by remember { mutableStateOf(settings.askBeforeChanges) }
    var useRoot by remember { mutableStateOf(settings.useRoot) }
    var workDir by remember { mutableStateOf(settings.workDir) }
    var modelMenu by remember { mutableStateOf(false) }
    var refresh by remember { mutableIntStateOf(0) }
    var rootStatus by remember { mutableStateOf<String?>(null) }

    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { refresh++ }

    fun openSettings(action: String, withPackage: Boolean = true) {
        try {
            val intent = Intent(action)
            if (withPackage) intent.data = Uri.parse("package:" + ctx.packageName)
            ctx.startActivity(intent)
        } catch (e: Exception) {
            try {
                ctx.startActivity(Intent(action))
            } catch (_: Exception) {
                Toast.makeText(ctx, "Einstellungsseite nicht verfügbar", Toast.LENGTH_SHORT).show()
            }
        }
    }

    Scaffold(modifier = modifier, topBar = { TopAppBar(title = { Text("Einstellungen") }) }) { padding ->
        Column(
            Modifier.padding(padding).padding(16.dp).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Section("Claude-Anbindung") {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    FilterChip(
                        selected = backend == AppSettings.BACKEND_PLAN,
                        onClick = { backend = AppSettings.BACKEND_PLAN; settings.backend = backend },
                        label = { Text("Claude-Abo") },
                    )
                    FilterChip(
                        selected = backend == AppSettings.BACKEND_API,
                        onClick = { backend = AppSettings.BACKEND_API; settings.backend = backend },
                        label = { Text("API-Key (Guthaben)") },
                    )
                }
                Spacer(Modifier.size(4.dp))
                if (backend == AppSettings.BACKEND_PLAN) ClaudePlanPanel(settings) else ApiKeyPanel(settings)
                Spacer(Modifier.size(8.dp))
                Text("Modell", style = MaterialTheme.typography.labelLarge)
                Box {
                    OutlinedButton(onClick = { modelMenu = true }) {
                        Text(AppSettings.MODELS.firstOrNull { it.first == model }?.second ?: model)
                    }
                    DropdownMenu(expanded = modelMenu, onDismissRequest = { modelMenu = false }) {
                        AppSettings.MODELS.forEach { (id, label) ->
                            DropdownMenuItem(text = { Text(label) }, onClick = {
                                model = id; settings.model = id; modelMenu = false
                            })
                        }
                    }
                }
                Spacer(Modifier.size(8.dp))
                Text("Denkaufwand (effort)", style = MaterialTheme.typography.labelLarge)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    AppSettings.EFFORTS.forEach { e ->
                        FilterChip(selected = effort == e, onClick = { effort = e; settings.effort = e }, label = { Text(e) })
                    }
                }
                Text(
                    if (backend == AppSettings.BACKEND_PLAN) "Höher = gründlicher, aber langsamer und verbraucht mehr von deinem Abo-Limit. 'high' ist ein guter Standard."
                    else "Höher = gründlicher, aber langsamer und teurer. 'high' ist ein guter Standard.",
                    style = MaterialTheme.typography.bodySmall,
                )
            }

            Section("Agent") {
                SwitchRow(
                    "Vor Änderungen fragen",
                    "Aus = automatischer Modus (Standard): Der Agent handelt sofort, ohne nachzufragen. " +
                        "An = Schreiben, Löschen, Shell-Befehle und Gerätesteuerung erst nach Bestätigung.",
                    ask,
                ) { ask = it; settings.askBeforeChanges = it }
                SwitchRow(
                    "Root verwenden",
                    "Nur auf gerooteten Geräten: erlaubt dem Agenten 'su' für vollen Systemzugriff.",
                    useRoot,
                ) { useRoot = it; settings.useRoot = it }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    TextButton(onClick = {
                        rootStatus = "prüfe…"
                        scope.launch {
                            val ok = withContext(Dispatchers.IO) { Shell.isRootAvailable() }
                            rootStatus = if (ok) "Root verfügbar ✓" else "Kein Root-Zugriff"
                        }
                    }) { Text("Root prüfen") }
                    rootStatus?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                }
                OutlinedTextField(
                    value = workDir,
                    onValueChange = { workDir = it; settings.workDir = it },
                    label = { Text("Arbeitsordner (für relative Pfade)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            }

            Section("Sprachassistent") {
                val isAssistant = remember(refresh) {
                    if (Build.VERSION.SDK_INT >= 29) ctx.getSystemService(RoleManager::class.java).isRoleHeld(RoleManager.ROLE_ASSISTANT) else false
                }
                val hasMic = remember(refresh) {
                    ctx.checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
                }
                StatusRow("DroidAgent ist Standard-Assistent", isAssistant)
                StatusRow("Mikrofon erlaubt", hasMic)
                Text(
                    "Wie Gemini oder Bixby: Lege DroidAgent als digitalen Assistenten fest. Dann öffnet langes Drücken der Home- bzw. " +
                        "Seitentaste das Assistenten-Fenster, hört zu und liest die Antwort vor.",
                    style = MaterialTheme.typography.bodySmall,
                )
                OutlinedButton(onClick = {
                    try {
                        ctx.startActivity(Intent(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS))
                    } catch (_: Exception) {
                        openSettings(Settings.ACTION_VOICE_INPUT_SETTINGS, withPackage = false)
                    }
                }) { Text("Als Standard-Assistent festlegen") }
                Text(
                    "Dort „Digitaler Assistent“ / „Assistent-App“ → DroidAgent wählen. Samsung: zusätzlich Einstellungen → Erweiterte Funktionen → " +
                        "Seitentaste → Gedrückt halten → „Digitaler Assistent“.",
                    style = MaterialTheme.typography.bodySmall,
                )
                OutlinedButton(onClick = {
                    ctx.startActivity(Intent(ctx, com.bollshii.droidagent.voice.AssistActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                }) { Text("Assistent jetzt testen") }
                VoiceReplySettings(settings)
            }

            HotwordSection(settings, refresh)

            AutoRebootSection(settings, refresh)

            Section("Berechtigungen") {
                val status = remember(refresh) { tools.permissionStatus() }
                status.forEach { (label, granted) ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            if (granted) Icons.Default.CheckCircle else Icons.Default.Close,
                            null,
                            tint = if (granted) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(Modifier.size(8.dp))
                        Text(label, style = MaterialTheme.typography.bodyMedium)
                    }
                }
                Spacer(Modifier.size(8.dp))
                if (Build.VERSION.SDK_INT >= 30) {
                    OutlinedButton(onClick = { openSettings(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION) }) {
                        Text("Zugriff auf alle Dateien erteilen")
                    }
                }
                OutlinedButton(onClick = { openSettings(Settings.ACTION_MANAGE_WRITE_SETTINGS) }) {
                    Text("Systemeinstellungen ändern erlauben")
                }
                OutlinedButton(onClick = { openSettings(Settings.ACTION_USAGE_ACCESS_SETTINGS, withPackage = false) }) {
                    Text("Nutzungsdatenzugriff erlauben")
                }
                if (Build.VERSION.SDK_INT >= 33) {
                    Spacer(Modifier.size(8.dp))
                    Text(
                        "„Zugriff verweigert“ / „Eingeschränkte Einstellung“? Android 13+ sperrt das bei Apps aus einer APK-Datei. " +
                            "Lösung: App-Info öffnen → oben rechts ⋮ → „Eingeschränkte Einstellungen zulassen“, bestätigen und die Berechtigung erneut erteilen.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                    OutlinedButton(onClick = { openSettings(Settings.ACTION_APPLICATION_DETAILS_SETTINGS) }) {
                        Text("App-Info öffnen")
                    }
                }
            }

            Section("Update") {
                UpdatePanel(remember { Updater(ctx, "droidagent", "DroidAgent.apk") })
            }

            TermuxSection()

            Section("Mehr Zugriff ohne Root (per PC/ADB)") {
                Text(
                    "Einige Rechte kann Android nur per ADB vergeben. USB-Debugging aktivieren, Handy an den PC anschließen und ausführen:",
                    style = MaterialTheme.typography.bodySmall,
                )
                val pkg = ctx.packageName
                val cmds = listOf(
                    "adb shell pm grant $pkg android.permission.READ_LOGS",
                    "adb shell pm grant $pkg android.permission.WRITE_SECURE_SETTINGS",
                    "adb shell pm grant $pkg android.permission.DUMP",
                    "adb shell appops set $pkg GET_USAGE_STATS allow",
                    "adb shell pm grant $pkg com.termux.permission.RUN_COMMAND",
                    "adb shell am force-stop $pkg",
                ).joinToString("\n")
                Text(cmds, fontFamily = FontFamily.Monospace, fontSize = 11.sp)
                TextButton(onClick = {
                    ctx.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("adb", cmds))
                    Toast.makeText(ctx, "Kopiert", Toast.LENGTH_SHORT).show()
                }) { Text("Befehle kopieren") }
                Text(
                    "Danach die App neu starten. READ_LOGS schaltet die Logs aller Apps frei, DUMP erlaubt dumpsys, WRITE_SECURE_SETTINGS das Ändern von Systemeinstellungen.",
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }
    }
}

@Composable
internal fun Section(title: String, content: @Composable () -> Unit) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.size(4.dp))
            content()
        }
    }
}

@Composable
internal fun StatusRow(label: String, ok: Boolean) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Icon(
            if (ok) Icons.Default.CheckCircle else Icons.Default.Close, null,
            tint = if (ok) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
            modifier = Modifier.size(18.dp),
        )
        Spacer(Modifier.size(8.dp))
        Text(label, style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
internal fun SwitchRow(title: String, subtitle: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title)
            Text(subtitle, style = MaterialTheme.typography.bodySmall)
        }
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

/** Settings for the Claude API: sign in on the Claude Platform, take over and check the API key. */
@Composable
private fun ApiKeyPanel(settings: AppSettings) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var apiKey by remember { mutableStateOf(settings.apiKey) }
    var keyStatus by remember { mutableStateOf<String?>(null) }
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(
            "Die Nutzung wird über die Claude-Plattform nach Verbrauch abgerechnet (Guthaben), nicht über ein claude.ai-Abo.",
            style = MaterialTheme.typography.bodySmall,
        )
        Button(onClick = { ApiKeyLogin.open(ctx) }, modifier = Modifier.fillMaxWidth()) {
            Text(if (apiKey.isBlank()) "Mit Claude-Konto anmelden" else "Neuen API-Key holen")
        }
        Text(
            "Öffnet die Claude-Plattform. Dort anmelden wie auf der Webseite, „Create Key“ antippen und den Key kopieren. " +
                "Zurück in der App wird er automatisch übernommen und geprüft.",
            style = MaterialTheme.typography.bodySmall,
        )
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = {
                val key = ApiKeyLogin.takeKeyFromClipboard(ctx)
                if (key == null) {
                    keyStatus = "Kein API-Key (sk-ant-…) in der Zwischenablage gefunden."
                } else {
                    apiKey = key; settings.apiKey = key
                    keyStatus = "prüfe…"
                    scope.launch { keyStatus = ApiKeyLogin.validate(key) ?: "API-Key funktioniert ✓" }
                }
            }) { Text("Aus Zwischenablage") }
            TextButton(enabled = apiKey.isNotBlank(), onClick = {
                keyStatus = "prüfe…"
                scope.launch { keyStatus = ApiKeyLogin.validate(apiKey.trim()) ?: "API-Key funktioniert ✓" }
            }) { Text("Key prüfen") }
        }
        keyStatus?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
        OutlinedTextField(
            value = apiKey,
            onValueChange = { apiKey = it; settings.apiKey = it },
            label = { Text("Anthropic API-Key") },
            placeholder = { Text("sk-ant-…") },
            singleLine = true,
            visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
            modifier = Modifier.fillMaxWidth(),
        )
        Text("Der Key wird nur lokal in der App gespeichert.", style = MaterialTheme.typography.bodySmall)
    }
}

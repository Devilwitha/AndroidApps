package com.bollshii.droidagent.ui

import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.bollshii.droidagent.AppSettings
import com.bollshii.droidagent.agent.ClaudeCode
import com.bollshii.droidagent.agent.RemoteControlService
import com.bollshii.droidagent.agent.Termux
import com.bollshii.droidagent.agent.ToolError
import kotlinx.coroutines.launch

/** Settings for the Claude plan: Claude Code in Termux (install, sign in, check, start command). */
@Composable
internal fun ClaudePlanPanel(settings: AppSettings) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var refresh by remember { mutableIntStateOf(0) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { refresh++ }
    val installed = remember(refresh) { Termux.isInstalled(ctx) }
    val allowed = remember(refresh) { Termux.hasPermission(ctx) }
    var ready by remember { mutableStateOf(settings.claudeCodeReady) }
    var status by remember { mutableStateOf<String?>(null) }
    var checking by remember { mutableStateOf(false) }
    var command by remember { mutableStateOf(settings.claudeCommand) }
    val permLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { refresh++ }

    fun inTermux(action: () -> Unit) {
        try {
            action()
        } catch (e: ToolError) {
            Toast.makeText(ctx, e.message, Toast.LENGTH_LONG).show()
        } catch (e: Exception) {
            Toast.makeText(ctx, "Termux: ${e.message}", Toast.LENGTH_LONG).show()
        }
    }

    Text(
        "Nutzt dein Claude-Abo (Pro/Max) wie Claude Code am PC, ohne API-Key und ohne Guthaben. Dafür läuft das offizielle " +
            "Claude Code in Termux auf dem Handy. DroidAgent schickt ihm deine Aufträge und gibt ihm seine Werkzeuge " +
            "(Dateien, Apps, Logs, Bildschirm). Die Nutzung zählt zu den Limits deines Abos.",
        style = MaterialTheme.typography.bodySmall,
    )
    StatusRow("Termux installiert", installed)
    StatusRow("DroidAgent darf Termux steuern", allowed)
    StatusRow("Claude Code angemeldet", ready)
    if (!installed) {
        OutlinedButton(onClick = {
            ctx.startActivity(
                Intent(Intent.ACTION_VIEW, Uri.parse("https://github.com/termux/termux-app/releases/latest"))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        }) { Text("Termux herunterladen (GitHub)") }
        Text("Oder am PC mit DroidSetup: „Termux + ADB für DroidAgent“.", style = MaterialTheme.typography.bodySmall)
    } else if (!allowed) {
        OutlinedButton(onClick = { permLauncher.launch(Termux.PERMISSION) }) { Text("Termux-Zugriff erlauben") }
    }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Button(enabled = installed && allowed, onClick = { inTermux { ClaudeCode.install(ctx) } }) {
            Text("Claude Code installieren")
        }
        OutlinedButton(enabled = installed && allowed, onClick = { inTermux { ClaudeCode.login(ctx, settings.claudeCommand) } }) {
            Text("Anmelden")
        }
    }
    OutlinedButton(enabled = installed && allowed && !checking, onClick = {
        checking = true
        status = "Prüfe … (der erste Start dauert einige Sekunden)"
        scope.launch {
            val s = try {
                ClaudeCode.status(ctx, settings.claudeCommand)
            } catch (e: ToolError) {
                ClaudeCode.Status(false, e.message ?: "Fehler")
            } catch (e: Exception) {
                ClaudeCode.Status(false, "${e.javaClass.simpleName}: ${e.message}")
            }
            settings.claudeCodeReady = s.signedIn
            ready = s.signedIn
            status = s.text
            checking = false
        }
    }) { Text("Prüfen") }
    status?.let { Text(it, fontFamily = FontFamily.Monospace, fontSize = 11.sp) }
    Text(
        "„Claude Code installieren“ öffnet Termux und richtet alles ein: Ubuntu (proot-distro, etwa 1 GB) und Claude Code mit dem " +
            "offiziellen Installer von Anthropic. Das dauert beim ersten Mal 5–15 Minuten. Am Ende meldest du dich an: den Link " +
            "lange drücken → „Open URL“ und im Browser mit deinem Claude-Konto anmelden. Zeigt die Seite einen Code, fügst du ihn " +
            "in Termux ein. Danach hier „Prüfen“ antippen.",
        style = MaterialTheme.typography.bodySmall,
    )
    OutlinedTextField(
        value = command,
        onValueChange = { command = it; settings.claudeCommand = it },
        label = { Text("Startbefehl für Claude Code (in Termux)") },
        textStyle = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 12.sp),
        modifier = Modifier.fillMaxWidth(),
    )
    if (command.trim() != ClaudeCode.DEFAULT_COMMAND) {
        TextButton(onClick = {
            command = ClaudeCode.DEFAULT_COMMAND
            settings.claudeCommand = ClaudeCode.DEFAULT_COMMAND
        }) { Text("Standard wiederherstellen") }
    }

    Spacer(Modifier.height(8.dp))
    Text("Remote Control (Fernsteuerung)", style = MaterialTheme.typography.titleSmall)
    Text(
        "Steuere den Agenten auf diesem Handy von claude.ai/code oder der Claude-App aus, z.B. am PC – mit allen " +
            "DroidAgent-Werkzeugen. Offizielle Funktion von Claude Code, läuft über dein Abo. Termux zeigt einen Link und " +
            "(Leertaste) einen QR-Code; in claude.ai/code erscheint die Sitzung als „${ClaudeCode.remoteName}“. Beim ersten " +
            "Start fragt Claude Code in Termux nach: mit y bestätigen. Freigaben für Aktionen bestätigst du auf dem Gerät, " +
            "mit dem du steuerst. Hinweis: Solange die Fernsteuerung verbunden ist, speichert Anthropic den Verlauf der Sitzung.",
        style = MaterialTheme.typography.bodySmall,
    )
    if (RemoteControlService.running) {
        StatusRow("Remote Control läuft", true)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = {
                ctx.packageManager.getLaunchIntentForPackage(Termux.PKG)?.let {
                    ctx.startActivity(it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                }
            }) { Text("Termux öffnen") }
            Button(onClick = { RemoteControlService.stop(ctx) }) { Text("Remote-Sitzung beenden") }
        }
    } else {
        Button(enabled = installed && allowed && ready, onClick = {
            try {
                RemoteControlService.start(ctx)
            } catch (e: Exception) {
                Toast.makeText(ctx, "Remote Control: ${e.message}", Toast.LENGTH_LONG).show()
            }
        }) { Text("Remote-Sitzung starten") }
        if (!ready) Text("Zuerst Claude Code installieren und anmelden („Prüfen“).", style = MaterialTheme.typography.bodySmall)
    }
    RemoteControlService.status.takeIf { it.isNotBlank() }?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
}

package com.bollshii.droidagent.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.bollshii.droidagent.agent.Termux
import com.bollshii.droidagent.agent.ToolError
import kotlinx.coroutines.launch

/** Settings section: Termux and local ADB, so the agent can run Linux tools and operate the phone without a PC. */
@Composable
internal fun TermuxSection() {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var refresh by remember { mutableIntStateOf(0) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { refresh++ }
    val installed = remember(refresh) { Termux.isInstalled(ctx) }
    val allowed = remember(refresh) { Termux.hasPermission(ctx) }
    var test by remember { mutableStateOf("") }
    var testing by remember { mutableStateOf(false) }
    val permLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { refresh++ }

    Section("Termux & ADB (Automatisierung auf dem Handy)") {
        Text(
            "Mit Termux kann DroidAgent Linux-Werkzeuge nutzen (python, git, curl …). Mit ADB in Termux bedient er das Handy selbst: " +
                "tippen, wischen, Text eingeben, Bildschirmfotos, Rechte setzen – ohne PC und ohne Root.",
            style = MaterialTheme.typography.bodySmall,
        )
        StatusRow("Termux installiert", installed)
        StatusRow("DroidAgent darf Termux steuern", allowed)
        if (!installed) {
            OutlinedButton(onClick = {
                ctx.startActivity(
                    Intent(Intent.ACTION_VIEW, Uri.parse("https://github.com/termux/termux-app/releases/latest"))
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
            }) { Text("Termux herunterladen (GitHub)") }
        } else if (!allowed) {
            OutlinedButton(onClick = { permLauncher.launch(Termux.PERMISSION) }) { Text("Termux-Zugriff erlauben") }
        }
        Text(
            "Am einfachsten richtet das Windows-Programm DroidSetup alles ein (Termux installieren, Rechte, ADB). " +
                "Von Hand: einmal in Termux ausführen:",
            style = MaterialTheme.typography.bodySmall,
        )
        Text(Termux.SETUP_COMMAND, fontFamily = FontFamily.Monospace, fontSize = 11.sp)
        TextButton(onClick = {
            ctx.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("termux", Termux.SETUP_COMMAND))
            Toast.makeText(ctx, "Kopiert", Toast.LENGTH_SHORT).show()
        }) { Text("Befehl kopieren") }
        Text(
            "Lokale ADB-Verbindung: am PC einmal 'adb tcpip 5555' (DroidSetup macht das), dann verbindet sich Termux mit 127.0.0.1:5555 – " +
                "die Abfrage „USB-Debugging zulassen?“ mit „Immer zulassen“ bestätigen. Hält bis zum Neustart. Ohne PC: Drahtloses Debugging " +
                "einschalten und in Termux einmal koppeln (adb pair 127.0.0.1:<Port> <Code>).",
            style = MaterialTheme.typography.bodySmall,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(enabled = installed && allowed && !testing, onClick = {
                testing = true
                test = "Teste …"
                scope.launch {
                    test = try {
                        val t = Termux.shell(ctx, "echo Termux OK; command -v adb >/dev/null && echo 'adb vorhanden' || echo 'adb fehlt (pkg install -y android-tools)'", 30)
                        val a = Termux.adbShell(ctx, "id -un; getprop ro.product.model", 30)
                        Termux.format(t, 30).trim() + "\n\nADB:\n" + Termux.format(a, 30).trim()
                    } catch (e: ToolError) {
                        e.message ?: "Fehler"
                    } catch (e: Exception) {
                        "${e.javaClass.simpleName}: ${e.message}"
                    }
                    testing = false
                }
            }) { Text("Verbindung testen") }
        }
        if (test.isNotEmpty()) Text(test, fontFamily = FontFamily.Monospace, fontSize = 11.sp)
    }
}

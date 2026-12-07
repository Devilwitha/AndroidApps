package com.bollshii.update

import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** "Update" section: checks the GitHub releases and installs a newer version with one tap. */
@Composable
fun UpdatePanel(updater: Updater) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var latest by remember { mutableStateOf<Updater.Release?>(null) }
    var checked by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var progress by remember { mutableStateOf<Float?>(null) }
    var message by remember { mutableStateOf<String?>(null) }
    var token by remember { mutableStateOf(updater.token) }
    var showToken by remember { mutableStateOf(updater.token.isBlank() && !updater.hasBuiltInToken) }
    var autoCheck by remember { mutableStateOf(updater.autoCheck) }
    val installStatus by Updater.installStatus.collectAsState()

    fun check() {
        if (busy) return
        scope.launch {
            busy = true
            message = null
            try {
                latest = withContext(Dispatchers.IO) { updater.latest() }
                checked = true
            } catch (e: Exception) {
                message = e.message ?: e.toString()
            }
            busy = false
        }
    }

    fun update(r: Updater.Release) {
        if (busy) return
        if (!updater.canInstall()) {
            message = "Erlaube „Unbekannte Apps installieren“ für diese App und tippe dann erneut auf „Jetzt aktualisieren“."
            try {
                ctx.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:" + ctx.packageName)))
            } catch (_: Exception) {
            }
            return
        }
        scope.launch {
            busy = true
            message = null
            progress = 0f
            try {
                val file = withContext(Dispatchers.IO) { updater.download(r) { p -> progress = p } }
                progress = null
                withContext(Dispatchers.IO) { updater.install(file) }
            } catch (e: Exception) {
                message = "Update fehlgeschlagen: ${e.message ?: e}"
            }
            progress = null
            busy = false
        }
    }

    LaunchedEffect(Unit) { if (updater.autoCheck) check() }

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Installiert: Version ${updater.installedName}", style = MaterialTheme.typography.bodyMedium)
        val r = latest
        when {
            updater.isNewer(r) && r != null -> {
                Text("Neue Version ${r.name} verfügbar", color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.titleSmall)
                Button(onClick = { update(r) }, enabled = !busy, modifier = Modifier.fillMaxWidth()) {
                    Text(if (progress != null) "Lädt … ${((progress ?: 0f) * 100).toInt()} %" else "Jetzt aktualisieren")
                }
            }
            checked && r != null -> Text("Du hast die neueste Version.", style = MaterialTheme.typography.bodySmall)
            checked -> Text("Noch kein Release auf GitHub gefunden.", style = MaterialTheme.typography.bodySmall)
        }
        progress?.let { p -> LinearProgressIndicator(progress = { p }, modifier = Modifier.fillMaxWidth()) }
        OutlinedButton(onClick = { check() }, enabled = !busy) { Text(if (busy && progress == null) "Suche …" else "Nach Updates suchen") }
        (message ?: installStatus)?.let {
            Text(it, style = MaterialTheme.typography.bodySmall, color = if (message != null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface)
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Beim Öffnen automatisch prüfen", Modifier.weight(1f))
            Switch(checked = autoCheck, onCheckedChange = { autoCheck = it; updater.autoCheck = it })
        }
        if (showToken) {
            OutlinedTextField(
                value = token,
                onValueChange = { token = it.trim(); updater.token = token },
                label = { Text(if (updater.hasBuiltInToken) "Eigener GitHub-Token (optional)" else "GitHub-Token (nur bei privatem Repo)") },
                singleLine = true,
                visualTransformation = PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                modifier = Modifier.fillMaxWidth(),
            )
            Text(
                "Solange ${Updater.REPO} privat ist, braucht die App einen Token zum Lesen der Releases: github.com → Settings → " +
                    "Developer settings → Fine-grained tokens → nur dieses Repo, Berechtigung „Contents: Read-only“. " +
                    "Der Token bleibt nur auf diesem Handy gespeichert.",
                style = MaterialTheme.typography.bodySmall,
            )
            TextButton(onClick = {
                try {
                    ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://github.com/settings/personal-access-tokens/new")))
                } catch (_: Exception) {
                }
            }) { Text("Token auf GitHub erstellen") }
        } else {
            if (updater.hasBuiltInToken && token.isBlank()) {
                Text("Der Zugang zu GitHub ist in die App eingebaut.", style = MaterialTheme.typography.bodySmall)
            }
            TextButton(onClick = { showToken = true }) {
                Text(if (token.isBlank()) "Eigenen GitHub-Token verwenden" else "GitHub-Token ändern")
            }
        }
    }
}

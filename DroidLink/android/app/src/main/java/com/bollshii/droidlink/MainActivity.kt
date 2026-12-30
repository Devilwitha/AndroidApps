package com.bollshii.droidlink

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionConfig
import android.media.projection.MediaProjectionManager
import android.net.ConnectivityManager
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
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
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.bollshii.update.UpdatePanel
import com.bollshii.update.Updater
import java.net.Inet4Address
import kotlin.concurrent.thread

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Light status bar icons on the dark background.
        enableEdgeToEdge(SystemBarStyle.dark(android.graphics.Color.TRANSPARENT), SystemBarStyle.dark(android.graphics.Color.TRANSPARENT))
        val autoStart = intent.getBooleanExtra("start_stream", false) && savedInstanceState == null
        if (savedInstanceState == null) handleRemote(intent)
        // The remote access runs until it is switched off; start it again if Android ended it.
        if (Remote.enabled(this) && !RemoteService.running) runCatching { RemoteService.start(this) }
        setContent { LinkTheme { App(autoStart) } }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleRemote(intent)
    }

    /**
     * Remote access settings from the intent (DroidLink.exe setup over USB, CI test):
     * remote_server (address), remote_enable (on/off), pair_code (pair with the open wireless debugging dialog),
     * restore_game (package for the orientation overrides), restore_run (check "Nach dem Neustart" now),
     * desk_address / desk_hub (+ desk_name): "PC steuern" with a PC in the network or at the remote access server.
     */
    private fun handleRemote(i: Intent?) {
        if (i == null) return
        i.getStringExtra("remote_server")?.let { Remote.setServer(this, it) }
        if (i.hasExtra("remote_enable")) {
            val on = i.getBooleanExtra("remote_enable", false)
            Remote.setEnabled(this, on)
            if (on) RemoteService.start(this) else RemoteService.stop(this)
        }
        // "Nach dem Neustart": package of the game (emulator test) and a run right away.
        i.getStringExtra("restore_game")?.let { Restore.setGame(this, it) }
        if (i.getBooleanExtra("restore_run", false)) Restore.run(this)
        // "PC steuern" straight away: by address in the network or by the PC's id at the remote access server.
        i.getStringExtra("desk_address")?.let { DeskActivity.open(this, Desk.Target(i.getStringExtra("desk_name") ?: it, address = it)) }
        i.getStringExtra("desk_hub")?.let { DeskActivity.open(this, Desk.Target(i.getStringExtra("desk_name") ?: "PC", hubId = it)) }
        i.getStringExtra("pair_code")?.let { code ->
            val app = applicationContext
            thread {
                try {
                    SelfAdb.showResult(app, SelfAdb.pairAndEnable(app, code), true)
                } catch (e: Exception) {
                    SelfAdb.showResult(app, e.message ?: e.javaClass.simpleName, false)
                }
            }
        }
    }
}

/** IPv4 address of the phone in the current network (Wi-Fi), for connecting by hand. */
private fun localIp(ctx: Context): String? {
    val cm = ctx.getSystemService(ConnectivityManager::class.java)
    val props = cm.getLinkProperties(cm.activeNetwork) ?: return null
    return props.linkAddresses.map { it.address }.firstOrNull { it is Inet4Address && !it.isLoopbackAddress }?.hostAddress
}

private fun accessibilityOn(ctx: Context): Boolean {
    val enabled = Settings.Secure.getString(ctx.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES).orEmpty()
    return ControlService.instance != null || enabled.contains("${ctx.packageName}/") && enabled.contains("ControlService")
}

private fun globalOn(ctx: Context, key: String) = Settings.Global.getInt(ctx.contentResolver, key, 0) == 1

private fun shizukuInstalled(ctx: Context) = try {
    ctx.packageManager.getPackageInfo("moe.shizuku.privileged.api", 0); true
} catch (_: PackageManager.NameNotFoundException) {
    false
}

@Composable
private fun App(autoStart: Boolean) {
    val ctx = LocalContext.current
    var refresh by remember { mutableIntStateOf(0) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        refresh++
        ShizukuInput.bind()
        Restore.autoRun(ctx) // "Nach dem Neustart" (Restore.kt)
    }
    val ip = remember(refresh) { localIp(ctx) }
    val a11y = remember(refresh) { accessibilityOn(ctx) }
    val canSecure = remember(refresh) { ctx.checkSelfPermission(Manifest.permission.WRITE_SECURE_SETTINGS) == PackageManager.PERMISSION_GRANTED }
    var usbDebug by remember(refresh) { mutableStateOf(globalOn(ctx, Settings.Global.ADB_ENABLED)) }
    var wifiDebug by remember(refresh) { mutableStateOf(globalOn(ctx, "adb_wifi_enabled")) }
    var taps by remember { mutableIntStateOf(0) }

    val notify = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
    val capture = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        val data = r.data
        if (r.resultCode == Activity.RESULT_OK && data != null) StreamService.start(ctx, r.resultCode, data)
    }
    fun startStream() {
        if (Build.VERSION.SDK_INT >= 33 && ctx.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            notify.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
        val mpm = ctx.getSystemService(MediaProjectionManager::class.java)
        // Whole screen (Android 14 would otherwise also offer a single app).
        capture.launch(
            if (Build.VERSION.SDK_INT >= 34) mpm.createScreenCaptureIntent(MediaProjectionConfig.createConfigForDefaultDisplay())
            else mpm.createScreenCaptureIntent()
        )
    }
    LaunchedEffect(autoStart) { if (autoStart && !StreamService.running) startStream() }

    Column(
        Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).safeDrawingPadding()
            .verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text("DroidLink", style = MaterialTheme.typography.headlineSmall)
        Text(
            "Zeigt diesen Bildschirm am Windows-PC und lässt dich ihn dort mit Maus, Tastatur und Controller steuern. " +
                "Am PC läuft DroidLink.exe.",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text("${StreamService.deviceName(ctx)} · ${ip ?: "kein WLAN"}", style = MaterialTheme.typography.bodyMedium)

        // ---------- what a restart of the phone undoes (RestoreUi.kt)
        RestoreCard()

        // ---------- own transmission
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("DroidLink-Übertragung (WLAN)", fontWeight = FontWeight.Bold)
                // While it runs, status, PIN and the stop button come first (also on the narrow cover screen).
                if (!StreamService.running) Text(
                    "Ohne Entwickleroptionen. Android fragt bei jedem Start, ob der Bildschirm aufgenommen werden darf. " +
                        "Über USB geht es auch, wenn am PC ADB eingerichtet ist (DroidLink.exe leitet dann weiter, ohne PIN).",
                    style = MaterialTheme.typography.bodySmall,
                )
                if (StreamService.running) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.size(10.dp).background(Color(0xFF4CD07D), CircleShape))
                        Spacer(Modifier.size(8.dp))
                        Text(StreamService.status, style = MaterialTheme.typography.bodyMedium)
                    }
                    Text(
                        "PIN ${StreamService.pin}",
                        fontSize = 34.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace,
                        color = MaterialTheme.colorScheme.primary,
                    )
                    Text("Adresse: ${ip ?: "-"} (Port ${Protocol.PORT})", style = MaterialTheme.typography.bodySmall)
                    if (StreamService.framesSent > 0) Text("${StreamService.framesSent} Bilder gesendet", style = MaterialTheme.typography.bodySmall)
                    Button(
                        onClick = { StreamService.stop(ctx) },
                        modifier = Modifier.fillMaxWidth(),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.error, contentColor = MaterialTheme.colorScheme.onError,
                        ),
                    ) { Text("■  Übertragung stoppen", fontWeight = FontWeight.Bold) }
                    Text(
                        "Stoppen geht auch über die Benachrichtigung oder am PC im DroidLink-Fenster.",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    if (StreamService.status.isNotBlank()) Text(StreamService.status, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                    else if (StreamService.ended.isNotBlank()) Text(StreamService.ended, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
                    Button(onClick = { startStream() }) { Text("Übertragung starten") }
                }

                Text("Steuerung vom PC", fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 6.dp))
                StatusRow("Bedienungshilfe (Tippen, Wischen, Zurück/Home, Text)", a11y)
                if (!a11y) OutlinedButton(onClick = {
                    ctx.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                }) { Text("Bedienungshilfe einschalten") }
                val shizukuText = when {
                    !shizukuInstalled(ctx) -> "Shizuku nicht installiert (DroidSetup Schritt 6)"
                    !ShizukuInput.running -> "Shizuku läuft nicht"
                    !ShizukuInput.permitted -> "Shizuku: DroidLink noch nicht erlaubt"
                    ShizukuInput.connected -> if (ShizukuInput.uhidGamepad) "Shizuku: volle Steuerung, Controller als echtes Gamepad" else "Shizuku: volle Steuerung, Controller als Tasten"
                    else -> "Shizuku: verbindet …"
                }
                StatusRow("$shizukuText – nötig für Tastatur-Kürzel und Controller", ShizukuInput.connected)
                if (ShizukuInput.running && !ShizukuInput.permitted) {
                    OutlinedButton(onClick = { ShizukuInput.requestPermission() }) { Text("Shizuku-Zugriff erlauben") }
                }
            }
        }

        // ---------- test
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("Steuerung testen", fontWeight = FontWeight.Bold)
                Box(
                    Modifier.fillMaxWidth().height(64.dp).background(MaterialTheme.colorScheme.primary.copy(alpha = 0.18f), RoundedCornerShape(12.dp))
                        .clickable { taps++ },
                    contentAlignment = Alignment.Center,
                ) { Text("Vom PC aus hier tippen: ${taps}×", fontWeight = FontWeight.Bold) }
            }
        }

        // ---------- the other direction: this phone controls a PC (DeskUi.kt); below the test field, whose
        // position must not move while the card fills in its search results
        DeskCard(refresh)

        // ---------- remote access (RemoteUi.kt)
        RemoteCard(refresh)

        // ---------- scrcpy
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("scrcpy (USB oder WLAN-ADB)", fontWeight = FontWeight.Bold)
                Text(
                    "Beste Bildqualität, Ton und Controller als echtes Gamepad. Braucht USB-Debugging bzw. „Drahtloses Debugging“ " +
                        "in den Entwickleroptionen. In DroidLink.exe das Handy wählen und „Mit scrcpy verbinden“. Beim ersten Mal per WLAN " +
                        "mit QR-Code: in DroidLink.exe „Mit QR-Code koppeln“, dann hier Drahtloses Debugging → „Gerät über QR-Code koppeln“ " +
                        "und den Code am PC scannen (oder „Gerät mit Kopplungscode koppeln“ und Adresse und Code in DroidLink.exe eingeben).",
                    style = MaterialTheme.typography.bodySmall,
                )
                StatusRow("USB-Debugging", usbDebug)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    StatusRow("Drahtloses Debugging", wifiDebug, Modifier.weight(1f))
                    if (canSecure) Switch(wifiDebug, {
                        try {
                            Settings.Global.putInt(ctx.contentResolver, "adb_wifi_enabled", if (it) 1 else 0)
                            wifiDebug = it
                        } catch (_: Exception) {
                        }
                    })
                }
                OutlinedButton(onClick = {
                    // Jumps to "Wireless debugging" in the developer options (tap it there for the QR code scanner).
                    ctx.startActivity(
                        Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS)
                            .putExtra(":settings:fragment_args_key", "toggle_adb_wireless")
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    )
                }) { Text("Drahtloses Debugging öffnen (QR-Code)") }
                if (!canSecure) Text(
                    "Tipp: DroidLink.exe → „App einrichten“ erlaubt DroidLink, Drahtloses Debugging selbst einzuschalten, " +
                        "und schaltet Bedienungshilfe und Aufnahme-Freigabe ein.",
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }

        UpdatePanel(remember { Updater(ctx, "droidlink", "DroidLink.apk") })
        Spacer(Modifier.height(24.dp))
    }
}

@Composable
private fun StatusRow(label: String, ok: Boolean, modifier: Modifier = Modifier) {
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        Text(if (ok) "✓" else "✗", color = if (ok) Color(0xFF4CD07D) else Color(0xFFE5675F), fontWeight = FontWeight.Bold)
        Spacer(Modifier.size(8.dp))
        Text(label, style = MaterialTheme.typography.bodySmall)
    }
}

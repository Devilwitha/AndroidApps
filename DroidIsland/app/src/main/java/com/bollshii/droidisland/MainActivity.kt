package com.bollshii.droidisland

import android.annotation.SuppressLint
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Error
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.app.NotificationManagerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.bollshii.droidisland.hinge.Hinge
import com.bollshii.update.UpdatePanel
import kotlinx.coroutines.launch
import com.bollshii.update.Updater

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        IslandSettings.init(this)
        enableEdgeToEdge()
        setContent {
            val dark = isSystemInDarkTheme()
            val scheme = when {
                Build.VERSION.SDK_INT >= 31 -> if (dark) dynamicDarkColorScheme(this) else dynamicLightColorScheme(this)
                dark -> darkColorScheme()
                else -> lightColorScheme()
            }
            MaterialTheme(colorScheme = scheme) { SettingsScreen() }
        }
    }
}

fun isAccessibilityEnabled(ctx: Context): Boolean {
    val enabled = Settings.Secure.getString(ctx.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES) ?: return false
    val me = ComponentName(ctx, IslandAccessibilityService::class.java)
    return enabled.split(':').any { ComponentName.unflattenFromString(it) == me }
}

fun isNotificationAccessEnabled(ctx: Context): Boolean =
    NotificationManagerCompat.getEnabledListenerPackages(ctx).contains(ctx.packageName)

@SuppressLint("BatteryLife")
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun SettingsScreen() {
    val ctx = LocalContext.current
    val cfg by IslandSettings.config.collectAsState()
    var refresh by remember { mutableIntStateOf(0) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { refresh++ }
    val a11y = remember(refresh) { isAccessibilityEnabled(ctx) }
    val notif = remember(refresh) { isNotificationAccessEnabled(ctx) }
    // Galaxy Z Fold & co. report a hinge sensor; the position is stored per screen (cover / inner).
    val foldable = remember { Build.VERSION.SDK_INT >= 30 && ctx.packageManager.hasSystemFeature(PackageManager.FEATURE_SENSOR_HINGE_ANGLE) }
    val conf = LocalConfiguration.current
    val large = isLargeScreen(conf.screenWidthDp, conf.screenHeightDp, 1f)
    val battery = remember(refresh) { ctx.getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(ctx.packageName) }

    fun open(intent: Intent) {
        try {
            ctx.startActivity(intent)
        } catch (_: Exception) {
        }
    }

    Scaffold(topBar = { TopAppBar(title = { Text("DroidIsland") }) }) { padding ->
        Column(
            Modifier.padding(padding).padding(16.dp).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Section("Einrichtung") {
                Status("Island anzeigen (Bedienungshilfe)", a11y)
                if (!a11y) Button(onClick = { open(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }) {
                    Text("Bedienungshilfe aktivieren")
                }
                Status("Benachrichtigungen & Musik (Benachrichtigungszugriff)", notif)
                if (!notif) Button(onClick = { open(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)) }) {
                    Text("Benachrichtigungszugriff erlauben")
                }
                Status("Akku-Optimierung aus (läuft immer)", battery)
                if (!battery) OutlinedButton(onClick = {
                    open(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:" + ctx.packageName)))
                }) { Text("Immer im Hintergrund erlauben") }
                if ((!a11y || !notif) && Build.VERSION.SDK_INT >= 33) {
                    Text(
                        "Ausgegraut oder „Eingeschränkte Einstellung“? Android sperrt das bei Apps aus einer APK-Datei. " +
                            "App-Info öffnen → oben rechts ⋮ → „Eingeschränkte Einstellungen zulassen“, dann erneut aktivieren.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                    OutlinedButton(onClick = {
                        open(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + ctx.packageName)))
                    }) { Text("App-Info öffnen") }
                }
            }

            Section("Update") {
                UpdatePanel(remember { Updater(ctx, "droidisland", "DroidIsland.apk") })
            }

            Section("Ausprobieren") {
                if (!a11y) Text("Erst die Bedienungshilfe aktivieren, dann erscheint die Island oben am Bildschirm.", style = MaterialTheme.typography.bodySmall)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = { Demo.trigger(ctx, "notification") }) { Text("Benachrichtigung") }
                    OutlinedButton(onClick = { Demo.trigger(ctx, "charging") }) { Text("Laden") }
                    OutlinedButton(onClick = { Demo.trigger(ctx, "ringer") }) { Text("Lautlos") }
                    OutlinedButton(onClick = { Demo.trigger(ctx, "media") }) { Text("Musik") }
                    OutlinedButton(onClick = { Demo.trigger(ctx, "expand") }) { Text("Musik groß") }
                    OutlinedButton(onClick = { Demo.trigger(ctx, "unfold") }) { Text("Aufklappen") }
                    OutlinedButton(onClick = { Demo.trigger(ctx, "fold") }) { Text("Zuklappen") }
                }
            }

            Section("Anzeigen") {
                Toggle("Pille auch ohne Aktivität zeigen", cfg.showIdle) { v -> IslandSettings.update { it.copy(showIdle = v) } }
                Toggle("Benachrichtigungen", cfg.notifications) { v -> IslandSettings.update { it.copy(notifications = v) } }
                Toggle("Musik / Medien", cfg.media) { v -> IslandSettings.update { it.copy(media = v) } }
                Toggle("Laden", cfg.charging) { v -> IslandSettings.update { it.copy(charging = v) } }
                Toggle("Lautlos / Vibration", cfg.ringer) { v -> IslandSettings.update { it.copy(ringer = v) } }
                Toggle("Im Querformat ausblenden", cfg.hideLandscape) { v -> IslandSettings.update { it.copy(hideLandscape = v) } }
                Toggle("Animation beim Auf- und Zuklappen (Fold)", cfg.foldAnimation) { v -> IslandSettings.update { it.copy(foldAnimation = v) } }
                if (cfg.foldAnimation) {
                    val duo by IslandBus.duoActive.collectAsState()
                    if (duo) {
                        Text(
                            "Duo Fold Live ist aktiv und zeichnet das Auf- und Zuklappen. DroidIsland lässt die Island nur zur neuen Kamera gleiten.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    } else {
                        Text("Stil der Klapp-Animation", style = MaterialTheme.typography.bodyMedium)
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            FilterChip(
                                selected = cfg.foldStyle == FOLD_STYLE_GLASS,
                                onClick = { IslandSettings.update { it.copy(foldStyle = FOLD_STYLE_GLASS) } },
                                label = { Text("Glas (wie Duo Fold Live)") },
                            )
                            FilterChip(
                                selected = cfg.foldStyle == FOLD_STYLE_VEIL,
                                onClick = { IslandSettings.update { it.copy(foldStyle = FOLD_STYLE_VEIL) } },
                                label = { Text("Schleier") },
                            )
                        }
                        if (cfg.foldStyle == FOLD_STYLE_GLASS) Text(
                            "Glas: Der Bildschirm wird beim Klappen am Scharnier gespiegelt, verwischt und abgedunkelt – wie bei Duo Fold Live. " +
                                "Braucht Android 13 und das Live-Scharnier (unten); sonst läuft der Schleier. „Aufklappen“ oben zeigt es auch ohne Klappen.",
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                }
                if (cfg.foldAnimation && (foldable || large)) {
                    Dial("Aufklappen: Verzögerung", cfg.foldDelayMs / 50 * 50, 0..1500, "ms") { v -> IslandSettings.update { it.copy(foldDelayMs = v / 50 * 50) } }
                    Dial("Aufklappen: Dauer", cfg.foldDurationMs / 50 * 50, 500..3000, "ms") { v -> IslandSettings.update { it.copy(foldDurationMs = v / 50 * 50) } }
                    val screenInfo by IslandBus.screenInfo.collectAsState()
                    val foldInfo by IslandBus.foldInfo.collectAsState()
                    Text(
                        listOf(screenInfo, foldInfo.ifEmpty { "Noch kein Auf- oder Zuklappen erkannt." })
                            .filter { it.isNotEmpty() }.joinToString("\n"),
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }

            if (foldable || large || Build.MANUFACTURER.equals("samsung", ignoreCase = true)) {
                Section("Live-Scharnier (Galaxy Z Fold)") { HingeSettings(cfg, refresh) }
            }

            Section("Größe & Position") {
                Text("Die Island richtet sich automatisch an der Frontkamera aus. Hier kannst du sie feinjustieren.", style = MaterialTheme.typography.bodySmall)
                Dial("Breite", cfg.idleWidth, 60..220, "dp") { v -> IslandSettings.update { it.copy(idleWidth = v) } }
                Dial("Höhe", cfg.idleHeight, 20..56, "dp") { v -> IslandSettings.update { it.copy(idleHeight = v) } }
                if (foldable || large) {
                    Text(
                        if (large) "Position gilt für den Innenbildschirm (aufgeklappt). Zum Einstellen des Außendisplays zuklappen."
                        else "Position gilt für das Außendisplay (zugeklappt). Zum Einstellen des Innenbildschirms aufklappen.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
                if (large) {
                    Dial("Horizontal", cfg.offsetXLarge, -400..400, "dp") { v -> IslandSettings.update { it.copy(offsetXLarge = v) } }
                    Dial("Vertikal", cfg.offsetYLarge, -40..80, "dp") { v -> IslandSettings.update { it.copy(offsetYLarge = v) } }
                } else {
                    Dial("Horizontal", cfg.offsetX, -150..150, "dp") { v -> IslandSettings.update { it.copy(offsetX = v) } }
                    Dial("Vertikal", cfg.offsetY, -40..80, "dp") { v -> IslandSettings.update { it.copy(offsetY = v) } }
                }
                Dial("Anzeigedauer", cfg.alertSeconds, 2..10, "s") { v -> IslandSettings.update { it.copy(alertSeconds = v) } }
                OutlinedButton(onClick = {
                    IslandSettings.update { IslandConfig() }
                }) { Text("Zurücksetzen") }
            }

            Section("Große Ansicht") {
                Text(
                    "Benachrichtigungen und die große Musikansicht. Mit „Benachrichtigung“ und „Musik groß“ oben siehst du die Änderung sofort.",
                    style = MaterialTheme.typography.bodySmall,
                )
                Dial("Maximale Breite", cfg.wideMaxWidth, 240..800, "dp") { v -> IslandSettings.update { it.copy(wideMaxWidth = v) } }
                Text(
                    "Höchstens so breit wie der Bildschirm. Große Werte = volle Breite, z. B. über den ganzen Innenbildschirm des Fold.",
                    style = MaterialTheme.typography.bodySmall,
                )
                Dial("Höhe Benachrichtigung", cfg.notifHeight, 64..140, "dp") { v -> IslandSettings.update { it.copy(notifHeight = v) } }
                Dial("Höhe Musikansicht", cfg.mediaHeight, 170..280, "dp") { v -> IslandSettings.update { it.copy(mediaHeight = v) } }
                Dial("Eckenrundung", cfg.wideCorner, 12..48, "dp") { v -> IslandSettings.update { it.copy(wideCorner = v) } }
                Dial("Musikansicht offen halten", cfg.mediaExpandSeconds, 4..30, "s") { v -> IslandSettings.update { it.copy(mediaExpandSeconds = v) } }
                OutlinedButton(onClick = {
                    val d = IslandConfig()
                    IslandSettings.update {
                        it.copy(
                            wideMaxWidth = d.wideMaxWidth, notifHeight = d.notifHeight, mediaHeight = d.mediaHeight,
                            wideCorner = d.wideCorner, mediaExpandSeconds = d.mediaExpandSeconds,
                        )
                    }
                }) { Text("Große Ansicht zurücksetzen") }
            }

            Text(
                "Tippen auf die Island öffnet die Benachrichtigung bzw. die Musiksteuerung. Langes Drücken schließt sie.",
                style = MaterialTheme.typography.bodySmall,
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun HingeSettings(cfg: IslandConfig, refresh: Int) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var output by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    val info by IslandBus.hingeInfo.collectAsState()
    val wallpaper = remember(refresh, output) { Hinge.foldWallpaperActive(ctx) }
    Text(
        "Island und Schleier folgen beim Auf- und Zuklappen live dem Scharnier, statt erst nach dem Bildschirmwechsel " +
            "loszulaufen. Samsung gibt den Winkel nur über seinen interaktiven Fold-Hintergrund heraus; ein kleiner Helfer " +
            "liest ihn mit ADB- oder Root-Rechten aus.",
        style = MaterialTheme.typography.bodySmall,
    )
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        listOf(Hinge.MODE_OFF to "Aus", Hinge.MODE_ADB to "ADB (PC)", Hinge.MODE_ROOT to "Root").forEach { (mode, label) ->
            FilterChip(
                selected = cfg.hingeMode == mode,
                onClick = { IslandSettings.update { it.copy(hingeMode = mode) }; output = "" },
                label = { Text(label) },
            )
        }
    }
    if (cfg.hingeMode == Hinge.MODE_OFF) return
    Status("Samsungs interaktiver Fold-Hintergrund aktiv", wallpaper)
    if (info.isNotEmpty()) Text(info, style = MaterialTheme.typography.bodySmall)
    if (!IslandBus.serviceRunning) Text("Erst die Bedienungshilfe aktivieren.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
    if (cfg.hingeMode == Hinge.MODE_ROOT) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(enabled = !busy, onClick = {
                busy = true
                output = "Setze den Fold-Hintergrund …"
                scope.launch { output = Hinge.rootWallpaper(ctx); busy = false }
            }) { Text("Fold-Hintergrund setzen") }
            OutlinedButton(enabled = !busy, onClick = {
                busy = true
                output = "Starte den Helfer …"
                scope.launch { output = Hinge.rootRestart(ctx); busy = false }
            }) { Text("Helfer neu starten") }
        }
        Text("Der Helfer startet mit Root von selbst (auch nach einem Neustart); beim ersten Mal fragt die Root-App nach.", style = MaterialTheme.typography.bodySmall)
    } else {
        Text(
            "Am PC: DroidSetup → „5. Live-Scharnier für DroidIsland“. Das setzt den Fold-Hintergrund auf beiden Bildschirmen und " +
                "startet den Helfer. Nach jedem Neustart des Handys dort einmal neu ausführen (der Helfer läuft dann weiter, bis zum nächsten Neustart).",
            style = MaterialTheme.typography.bodySmall,
        )
        OutlinedButton(onClick = {
            ctx.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("ADB", Hinge.adbCommands()))
            output = "ADB-Befehle kopiert:\n" + Hinge.adbCommands()
        }) { Text("ADB-Befehle kopieren") }
    }
    if (output.isNotEmpty()) Text(output, style = MaterialTheme.typography.bodySmall)
    Text(
        "Warum kein eigenes Bild als Hintergrund? Den Winkel liefert nur Samsungs Fold-Hintergrund, und nur solange er der " +
            "aktive Hintergrund ist – mit einem Foto läuft er gar nicht. Ein Foto darüberzulegen ginge nur mit einer zusätzlichen " +
            "Ebene über dem Startbildschirm, die beim Entsperren kurz flackert. Deinen Sperrbildschirm ändert das hier nicht.",
        style = MaterialTheme.typography.bodySmall,
    )
}

@Composable
private fun Section(title: String, content: @Composable () -> Unit) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            content()
        }
    }
}

@Composable
private fun Status(label: String, ok: Boolean) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Icon(
            if (ok) Icons.Default.CheckCircle else Icons.Default.Error, null,
            tint = if (ok) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
            modifier = Modifier.size(20.dp),
        )
        Spacer(Modifier.size(8.dp))
        Text(label)
    }
}

@Composable
private fun Toggle(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f))
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

@Composable
private fun Dial(label: String, value: Int, range: IntRange, unit: String, onChange: (Int) -> Unit) {
    Column {
        Text("$label: $value $unit", style = MaterialTheme.typography.bodyMedium)
        Slider(
            value = value.toFloat(),
            onValueChange = { onChange(it.toInt()) },
            valueRange = range.first.toFloat()..range.last.toFloat(),
        )
    }
}

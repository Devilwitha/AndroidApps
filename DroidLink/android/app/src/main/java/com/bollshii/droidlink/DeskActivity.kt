package com.bollshii.droidlink

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.WindowManager
import android.view.inputmethod.InputMethodManager
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DesktopWindows
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.Keyboard
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Mouse
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.TouchApp
import androidx.compose.material.icons.filled.VolumeOff
import androidx.compose.material.icons.filled.VolumeUp
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import kotlinx.coroutines.delay

/** Full-screen viewer of "PC steuern": the PC's screen, a menu, the key row and the soft keyboard. */
class DeskActivity : ComponentActivity() {
    companion object {
        /** Connects to [t] (null: show the current connection) and opens the viewer. */
        fun open(ctx: Context, t: Desk.Target?) {
            if (t != null) Desk.connect(ctx, t)
            ctx.startActivity(Intent(ctx, DeskActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP))
        }
    }

    private var view: DeskView? = null
    private val handler = Handler(Looper.getMainLooper())
    // In the background without sound there is nothing to keep the connection for.
    private val idleDisconnect = Runnable { if (Desk.codec == DeskProtocol.CODEC_OFF) Desk.disconnect(this) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        // the whole screen for the PC's picture, also beside a camera cutout (the menu keeps clear of it)
        window.attributes = window.attributes.apply { layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS }
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowCompat.getInsetsController(window, window.decorView).apply {
            hide(WindowInsetsCompat.Type.systemBars())
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() = leave()
        })
        setContent { LinkTheme { DeskScreen() } }
    }

    override fun onStart() {
        super.onStart()
        handler.removeCallbacks(idleDisconnect)
        Desk.setVisible(true)
        view?.requestRender()
    }

    override fun onStop() {
        super.onStop()
        if (!isChangingConfigurations) {
            Desk.setVisible(false)
            if (Desk.running) handler.postDelayed(idleDisconnect, 60_000)
        }
    }

    override fun onDestroy() {
        if (Desk.view === view) Desk.view = null
        view?.release()
        super.onDestroy()
    }

    /** Back: the sound plays on in the background if it is on, otherwise the connection ends. */
    private fun leave() {
        if (Desk.codec == DeskProtocol.CODEC_OFF || !Desk.running) Desk.disconnect(this, DeskStore.lockOnExit(this))
        finish()
    }

    private fun keyboard(show: Boolean) {
        val v = view ?: return
        val imm = getSystemService(InputMethodManager::class.java)
        if (show) {
            v.requestFocus()
            imm.showSoftInput(v, 0)
        } else imm.hideSoftInputFromWindow(v.windowToken, 0)
    }

    @Composable
    private fun DeskScreen() {
        var menu by remember { mutableStateOf(true) }
        var keyRow by remember { mutableStateOf(false) }
        var touchpad by remember { mutableStateOf(DeskStore.touchpad(this)) }
        val imeOpen = WindowInsets.ime.getBottom(LocalDensity.current) > 0
        LaunchedEffect(Desk.state) {
            // the menu folds away a few seconds after connecting, a small button brings it back
            if (Desk.state == Desk.State.CONNECTED) {
                delay(5000)
                menu = false
            }
        }
        Box(Modifier.fillMaxSize().background(Color.Black).imePadding()) {
            AndroidView(
                factory = { c ->
                    DeskView(c).also { v ->
                        view = v
                        Desk.view = v
                        v.onTouchStart = { if (menu) menu = false }
                    }
                },
                modifier = Modifier.fillMaxSize(),
            )

            Column(Modifier.align(Alignment.TopCenter).fillMaxWidth().safeDrawingPadding()) {
                if (menu) Toolbar(
                    touchpad = touchpad,
                    keyRow = keyRow,
                    onKeyboard = { keyRow = true; keyboard(!imeOpen) },
                    onKeys = { keyRow = !keyRow },
                    onMode = {
                        touchpad = !touchpad
                        view?.touchpad = touchpad
                        DeskStore.setTouchpad(this@DeskActivity, touchpad)
                    },
                    onClose = { Desk.disconnect(this@DeskActivity, DeskStore.lockOnExit(this@DeskActivity)); finish() },
                    onFold = { menu = false },
                )
                if ((keyRow || imeOpen) && Desk.state == Desk.State.CONNECTED) KeyRow()
            }
            if (!menu) {
                Surface(
                    onClick = { menu = true },
                    shape = RoundedCornerShape(50),
                    color = Color(0x99202330),
                    modifier = Modifier.align(Alignment.TopEnd).safeDrawingPadding().padding(8.dp).size(40.dp),
                ) { Box(contentAlignment = Alignment.Center) { Icon(Icons.Filled.Menu, "Menü", tint = Color.White) } }
            }

            // info from the PC (locked, disconnected session, no picture)
            if (Desk.state == Desk.State.CONNECTED && Desk.infoCode != DeskProtocol.INFO_OK && Desk.infoText.isNotBlank()) {
                Card(
                    Modifier.align(Alignment.Center).padding(24.dp).widthIn(max = 460.dp),
                    colors = CardDefaults.cardColors(containerColor = Color(0xEE1D2030)),
                ) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text(Desk.infoText, color = Color.White)
                        if (Desk.infoCode == DeskProtocol.INFO_DISCONNECTED) Button(onClick = { Desk.wakeScreen() }) { Text("Bildschirm wecken") }
                    }
                }
            }
            when (Desk.state) {
                Desk.State.CONNECTING -> Card(
                    Modifier.align(Alignment.Center).padding(24.dp),
                    colors = CardDefaults.cardColors(containerColor = Color(0xEE1D2030)),
                ) {
                    Row(Modifier.padding(20.dp), verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp)
                        Spacer(Modifier.size(12.dp))
                        Text(Desk.status.ifBlank { "Verbinde …" }, color = Color.White)
                    }
                }
                Desk.State.PIN -> PinDialog()
                Desk.State.ERROR -> Card(
                    Modifier.align(Alignment.Center).padding(24.dp).widthIn(max = 460.dp),
                    colors = CardDefaults.cardColors(containerColor = Color(0xEE1D2030)),
                ) {
                    Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text("Keine Verbindung zu ${Desk.target?.name ?: "dem PC"}", color = Color.White, fontWeight = FontWeight.Bold)
                        Text(Desk.error, color = Color(0xFFFFB4AB))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            if (Desk.keyChanged) Button(onClick = { Desk.forgetKey(this@DeskActivity) }) { Text("Neu koppeln") }
                            else Button(onClick = { Desk.target?.let { Desk.connect(this@DeskActivity, it) } }) { Text("Neu verbinden") }
                            OutlinedButton(onClick = { Desk.disconnect(this@DeskActivity); finish() }) { Text("Schließen") }
                        }
                    }
                }
                Desk.State.IDLE -> Card(
                    Modifier.align(Alignment.Center).padding(24.dp),
                    colors = CardDefaults.cardColors(containerColor = Color(0xEE1D2030)),
                ) {
                    Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text("Nicht verbunden.", color = Color.White)
                        OutlinedButton(onClick = { finish() }) { Text("Schließen") }
                    }
                }
                Desk.State.CONNECTED -> Unit
            }
        }
    }

    @Composable
    private fun Toolbar(
        touchpad: Boolean, keyRow: Boolean, onKeyboard: () -> Unit, onKeys: () -> Unit, onMode: () -> Unit, onClose: () -> Unit, onFold: () -> Unit,
    ) {
        var soundMenu by remember { mutableStateOf(false) }
        var qualityMenu by remember { mutableStateOf(false) }
        var moreMenu by remember { mutableStateOf(false) }
        var lockOnExit by remember { mutableStateOf(DeskStore.lockOnExit(this)) }
        Surface(color = Color(0xE6151720), modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.padding(horizontal = 6.dp, vertical = 4.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Row(Modifier.weight(1f).horizontalScroll(rememberScrollState()), verticalAlignment = Alignment.CenterVertically) {
                        ToolButton(Icons.Filled.Keyboard, "Tastatur", onClick = onKeyboard)
                        ToolButton(if (touchpad) Icons.Filled.Mouse else Icons.Filled.TouchApp, if (touchpad) "Touchpad" else "Touch", onClick = onMode)
                        Box {
                            ToolButton(
                                if (Desk.codec == DeskProtocol.CODEC_OFF) Icons.Filled.VolumeOff else Icons.Filled.VolumeUp,
                                when (Desk.codec) { DeskProtocol.CODEC_OFF -> "Ton aus"; DeskProtocol.CODEC_ADPCM -> "Ton sparsam"; else -> "Ton" },
                            ) { soundMenu = true }
                            DropdownMenu(soundMenu, { soundMenu = false }) {
                                for ((c, label) in listOf(
                                    DeskProtocol.CODEC_PCM to "Ton: beste Qualität (~1,5 Mbit/s)",
                                    DeskProtocol.CODEC_ADPCM to "Ton: sparsam (~0,4 Mbit/s)",
                                    DeskProtocol.CODEC_OFF to "Ton aus",
                                )) DropdownMenuItem(text = { Text((if (Desk.codec == c) "✓ " else "    ") + label) }, onClick = {
                                    Desk.setCodec(this@DeskActivity, c)
                                    soundMenu = false
                                })
                            }
                        }
                        Box {
                            ToolButton(Icons.Filled.Tune, Desk.presets[Desk.preset.coerceIn(0, Desk.presets.size - 1)].label) { qualityMenu = true }
                            DropdownMenu(qualityMenu, { qualityMenu = false }) {
                                Desk.presets.forEachIndexed { i, p ->
                                    val detail = (if (p.edge == 0) "volle Auflösung" else "${p.edge} px") + ", ${p.fps} Bilder/s"
                                    DropdownMenuItem(text = { Text((if (Desk.preset == i) "✓ " else "    ") + "${p.label} ($detail)") }, onClick = {
                                        Desk.setPreset(this@DeskActivity, i)
                                        qualityMenu = false
                                    })
                                }
                            }
                        }
                        if (Desk.monitors > 1) ToolButton(Icons.Filled.DesktopWindows, "Bildschirm ${Desk.monitor + 1}/${Desk.monitors}") { Desk.nextMonitor() }
                        Box {
                            ToolButton(Icons.Filled.MoreVert, "Mehr") { moreMenu = true }
                            DropdownMenu(moreMenu, { moreMenu = false }) {
                                DropdownMenuItem(text = { Text((if (keyRow) "✓ " else "    ") + "Tastenleiste (Strg, Alt, Pfeile, F-Tasten)") }, onClick = { onKeys(); moreMenu = false })
                                DropdownMenuItem(text = { Text("    Zoom zurücksetzen") }, onClick = { view?.resetZoom(); moreMenu = false })
                                DropdownMenuItem(text = { Text("    PC jetzt sperren") }, onClick = { Desk.send(DeskProtocol.action(DeskProtocol.ACTION_LOCK)); moreMenu = false })
                                DropdownMenuItem(
                                    text = {
                                        Row(verticalAlignment = Alignment.CenterVertically) {
                                            Checkbox(lockOnExit, null)
                                            Text("PC beim Trennen sperren")
                                        }
                                    },
                                    onClick = {
                                        lockOnExit = !lockOnExit
                                        DeskStore.setLockOnExit(this@DeskActivity, lockOnExit)
                                    },
                                )
                            }
                        }
                    }
                    // always reachable, also when the tools above scroll
                    ToolButton(Icons.Filled.Close, "Trennen", onClick = onClose)
                    ToolButton(Icons.Filled.ExpandLess, "Einklappen", onClick = onFold)
                }
                val line = listOfNotNull(
                    Desk.target?.name?.let { "${Desk.pcName.ifBlank { it }}" },
                    Desk.status.ifBlank { null },
                    Desk.soundNote.ifBlank { null },
                ).joinToString(" · ")
                if (line.isNotBlank()) Text(line, color = Color(0xFFB8BBCC), fontSize = 11.sp, modifier = Modifier.padding(start = 6.dp, bottom = 2.dp))
                Text(
                    if (touchpad) "Touchpad: Finger bewegt den Zeiger · Tippen = Klick · Halten + Ziehen = Ziehen · zwei Finger tippen = Rechtsklick, ziehen = Scrollen · Spreizen = Zoom"
                    else "Touch: Tippen = Klick · Ziehen = Ziehen · Halten = Rechtsklick · zwei Finger = Scrollen · Spreizen = Zoom",
                    color = Color(0xFF8E91A4), fontSize = 10.sp, modifier = Modifier.padding(start = 6.dp, bottom = 2.dp),
                )
            }
        }
    }

    @Composable
    private fun ToolButton(icon: ImageVector, label: String, onClick: () -> Unit) {
        Surface(onClick = onClick, color = Color.Transparent, shape = RoundedCornerShape(10.dp)) {
            Column(Modifier.padding(horizontal = 8.dp, vertical = 4.dp).widthIn(min = 52.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Icon(icon, label, tint = Color.White, modifier = Modifier.size(22.dp))
                Text(label, color = Color(0xFFDADCE8), fontSize = 10.sp, maxLines = 1)
            }
        }
    }

    @Composable
    private fun KeyRow() {
        Surface(color = Color(0xE6151720), modifier = Modifier.fillMaxWidth()) {
            Row(Modifier.horizontalScroll(rememberScrollState()).padding(4.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                Key("Esc") { DeskKeys.press(DeskProtocol.VK_ESCAPE) }
                Key("Tab") { DeskKeys.press(DeskProtocol.VK_TAB) }
                Key("Strg", DeskKeys.ctrl) { DeskKeys.ctrl = !DeskKeys.ctrl }
                Key("Alt", DeskKeys.alt) { DeskKeys.alt = !DeskKeys.alt }
                Key("⇧", DeskKeys.shift) { DeskKeys.shift = !DeskKeys.shift }
                Key("Win", DeskKeys.win) { DeskKeys.toggleWin() }
                Key("Entf") { DeskKeys.press(DeskProtocol.VK_DELETE) }
                Key("⌫") { DeskKeys.press(DeskProtocol.VK_BACK) }
                Key("⏎") { DeskKeys.press(DeskProtocol.VK_RETURN) }
                Key("←") { DeskKeys.press(DeskProtocol.VK_LEFT) }
                Key("↑") { DeskKeys.press(DeskProtocol.VK_UP) }
                Key("↓") { DeskKeys.press(DeskProtocol.VK_DOWN) }
                Key("→") { DeskKeys.press(DeskProtocol.VK_RIGHT) }
                Key("Pos1") { DeskKeys.press(DeskProtocol.VK_HOME) }
                Key("Ende") { DeskKeys.press(DeskProtocol.VK_END) }
                Key("Bild↑") { DeskKeys.press(DeskProtocol.VK_PRIOR) }
                Key("Bild↓") { DeskKeys.press(DeskProtocol.VK_NEXT) }
                for (i in 1..12) Key("F$i") { DeskKeys.press(DeskProtocol.VK_F1 + i - 1) }
                Key("Druck") { DeskKeys.press(DeskProtocol.VK_SNAPSHOT) }
            }
        }
    }

    @Composable
    private fun Key(label: String, held: Boolean = false, onClick: () -> Unit) {
        Surface(
            onClick = onClick,
            color = if (held) MaterialTheme.colorScheme.primary else Color(0xFF2A2D3C),
            shape = RoundedCornerShape(8.dp),
        ) {
            Text(
                label, color = if (held) MaterialTheme.colorScheme.onPrimary else Color.White, fontSize = 13.sp,
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
            )
        }
    }

    @Composable
    private fun PinDialog() {
        var pin by remember { mutableStateOf("") }
        val focus = remember { FocusRequester() }
        LaunchedEffect(Unit) {
            delay(300)
            runCatching { focus.requestFocus() } // the keyboard comes up by itself
        }
        AlertDialog(
            onDismissRequest = {},
            title = { Text("Mit ${Desk.target?.name ?: "dem PC"} koppeln") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        "Die PIN steht am PC in DroidLink.exe auf dem Reiter „PC freigeben“ (oder: DroidLink.exe --share-status). " +
                            "Nur einmal nötig, danach verbindet sich dieses Handy ohne PIN – auch unterwegs." +
                            if (Desk.pinTries in 1..4) "\nFalsche PIN – noch ${Desk.pinTries} Versuche." else "",
                    )
                    OutlinedTextField(
                        pin, { v -> pin = v.filter { it.isDigit() }.take(8) },
                        label = { Text("PIN") }, singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                        modifier = Modifier.focusRequester(focus),
                    )
                }
            },
            confirmButton = { TextButton(enabled = pin.length >= 6, onClick = { Desk.submitPin(pin); keyboard(false) }) { Text("Koppeln") } },
            dismissButton = { TextButton(onClick = { Desk.disconnect(this@DeskActivity); finish() }) { Text("Abbrechen") } },
        )
    }
}

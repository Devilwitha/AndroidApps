package com.bollshii.droidplay

import android.content.Intent
import android.content.res.Configuration
import android.graphics.RectF
import android.os.Bundle
import android.os.VibrationEffect
import android.os.Vibrator
import android.util.Log
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.WindowManager
import android.widget.FrameLayout
import androidx.activity.ComponentActivity
import androidx.activity.addCallback
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.lifecycleScope
import com.swordfish.libretrodroid.GLRetroView
import com.swordfish.libretrodroid.GLRetroViewData
import com.swordfish.libretrodroid.ShaderConfig
import com.swordfish.libretrodroid.Variable
import com.swordfish.libretrodroid.ViewportAlignment
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException

/**
 * Plays one game: downloads the core if needed and runs it with LibretroDroid (OpenGL ES), with on-screen
 * controls, game controllers, save states and automatic saving.
 */
class GameActivity : ComponentActivity() {
    companion object {
        const val EXTRA_PATH = "path"
        /** Optional core id (otherwise the one chosen in the settings), used by the CI test. */
        const val EXTRA_CORE = "core"
        private const val TAG = "DroidPlay"
        private const val AUTO_SLOT = "auto"
        /** libretro RETRO_DEVICE_JOYPAD: the controller DroidPlay sets on port 0 for cores that need one. */
        private const val RETRO_DEVICE_JOYPAD = 1
        private const val WII_DEVICE_OPTION = "dolphin_wiimote_default_device"
    }

    private lateinit var settings: PlaySettings
    private lateinit var system: GameSystem
    private lateinit var core: Core
    private lateinit var source: File
    private lateinit var root: FrameLayout
    private var retroView: GLRetroView? = null

    private var status by mutableStateOf<String?>("Wird vorbereitet …")
    private var progress by mutableStateOf<Float?>(null)
    private var error by mutableStateOf<String?>(null)
    private var menuOpen by mutableStateOf(false)
    private var showControls by mutableStateOf(true)
    private var speed by mutableIntStateOf(1)
    private var portrait by mutableStateOf(true)
    private var toast by mutableStateOf<String?>(null)
    private var pad by mutableStateOf(Pad.GB)
    private var frames = 0
    private var running = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        settings = PlaySettings(this)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        window.attributes.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        WindowInsetsControllerCompat(window, window.decorView).apply {
            hide(WindowInsetsCompat.Type.systemBars())
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
        portrait = resources.configuration.orientation != Configuration.ORIENTATION_LANDSCAPE
        root = FrameLayout(this).apply { setBackgroundColor(android.graphics.Color.BLACK) }
        root.addView(ComposeView(this).apply { setContent { PlayTheme { Overlay() } } })
        setContentView(root)
        onBackPressedDispatcher.addCallback(this) { toggleMenu() }

        val path = intent.getStringExtra(EXTRA_PATH)
        val file = path?.let { File(it) }
        val sys = file?.let { Library.systemFor(it) }
        if (file == null || sys == null || !file.isFile) {
            error = "Spiel nicht gefunden oder nicht unterstützt:\n${path ?: "-"}"
            status = null
            return
        }
        source = file
        system = sys
        core = intent.getStringExtra(EXTRA_CORE)?.let { id -> sys.cores.firstOrNull { it.id == id } } ?: settings.coreFor(sys)
        pad = settings.padFor(sys)
        lifecycleScope.launch { start() }
    }

    private suspend fun start() {
        try {
            if (!CoreStore.available(core)) {
                throw IOException("${core.name} gibt es nicht für dieses Gerät. In den Einstellungen einen anderen Kern für ${system.label} wählen.")
            }
            if (!CoreStore.installed(this, core)) {
                status = "${core.name} wird heruntergeladen …"
                progress = 0f
                CoreStore.download(this, core) { p -> progress = p }
            } else if (!CoreStore.systemFilesReady(core)) {
                status = "${core.systemFiles?.label} werden heruntergeladen …"
                progress = 0f
                CoreStore.downloadSystemFiles(core) { p -> progress = p }
            }
            status = "${source.nameWithoutExtension} wird geladen …"
            progress = null
            val rom = withContext(Dispatchers.IO) { Library.prepare(this@GameActivity, source) }
            val sram = withContext(Dispatchers.IO) { sramFile().takeIf { it.isFile }?.readBytes() }
            createView(rom, sram)
            settings.addRecent(source.absolutePath)
        } catch (e: Exception) {
            Log.e(TAG, "Start fehlgeschlagen", e)
            status = null
            error = e.message ?: e.javaClass.simpleName
        }
    }

    private fun createView(rom: File, sram: ByteArray?) {
        val data = GLRetroViewData(this).apply {
            coreFilePath = CoreStore.file(this@GameActivity, core).absolutePath
            gameFilePath = rom.absolutePath
            systemDirectory = Dirs.system.absolutePath
            savesDirectory = Dirs.saves(system).absolutePath
            variables = coreVariables().map { (k, v) -> Variable(k, v) }.toTypedArray()
            saveRAMState = sram
            // Crisp pixels for the 2D handhelds; 3DS, GameCube and Wii are rendered at their own resolution.
            shader = if (system.is3d) ShaderConfig.Default else ShaderConfig.Sharp
            preferLowLatencyAudio = true
            rumbleEventsEnabled = true
            viewportAlignment = if (portrait) ViewportAlignment.TOP else ViewportAlignment.CENTER
        }
        val view = GLRetroView(this, data)
        retroView = view
        root.addView(view, 0, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        lifecycle.addObserver(view)
        lifecycleScope.launch {
            view.getGLRetroErrors().collect { code ->
                Log.e(TAG, "LibretroDroid-Fehler $code (${core.id})")
                error = describe(code)
            }
        }
        lifecycleScope.launch {
            view.getGLRetroEvents().collect { if (it is GLRetroView.GLRetroEvents.FrameRendered) onFrame() }
        }
        lifecycleScope.launch {
            view.getRumbleEvents().collect { r ->
                val strength = maxOf(r.strengthWeak, r.strengthStrong)
                if (strength > 0.05f) vibrate((strength * 255).toInt().coerceIn(1, 255))
            }
        }
        Log.i(TAG, "Starte ${source.name} mit ${core.id} (${CoreStore.abi})")
    }

    /** The core's options; for Wii games also the chosen Wii controller (Dolphin's device for every Wii port). */
    private fun coreVariables(): Map<String, String> =
        if (system == GameSystem.WII) core.variables + (WII_DEVICE_OPTION to settings.wiiController.coreValue) else core.variables

    /** Switches the Wii controller while playing: Dolphin applies a changed device option right away. */
    private fun nextWiiController() {
        val all = WiiController.entries
        val next = all[(settings.wiiController.ordinal + 1) % all.size]
        settings.wiiController = next
        pad = next.pad
        retroView?.updateVariables(Variable(WII_DEVICE_OPTION, next.coreValue))
        showToast("Wii-Steuerung: ${next.label}")
    }

    /**
     * Picture area: in portrait with on-screen controls the picture stays above them (DS/3DS touch screen not
     * covered); otherwise the whole screen. Touches are mapped to the picture by LibretroDroid.
     */
    private fun applyLayout() {
        val view = retroView ?: return
        if (!running) return
        view.viewportAlignment = if (portrait) ViewportAlignment.TOP else ViewportAlignment.CENTER
        view.viewport = if (portrait && showControls) {
            val m = resources.displayMetrics
            val controlsPx = (300f * settings.padScale + 48f) * m.density
            RectF(0f, 0f, 1f, (1f - controlsPx / m.heightPixels).coerceIn(0.45f, 1f))
        } else {
            RectF(0f, 0f, 1f, 1f)
        }
    }

    private fun onFrame() {
        frames++
        if (frames == 1) {
            status = null
            running = true
            applyLayout()
            lifecycleScope.launch { snapshotFlow { showControls }.collect { applyLayout() } }
            Log.i(TAG, "Erstes Bild: ${source.name} läuft mit ${core.id}")
            // Dolphin reads no input until the frontend puts a controller on the port (on the emulation thread).
            if (core.needsController) retroView?.let { v ->
                v.queueEvent {
                    v.setControllerType(0, RETRO_DEVICE_JOYPAD)
                    Log.i(TAG, "Controller an Anschluss 1 gesetzt (${core.id}${if (system == GameSystem.WII) ", " + settings.wiiController.coreValue else ""})")
                }
            }
            // Continue where the game was left (automatic save state).
            if (settings.autoResume && !system.bigStates) {
                val f = stateFile(AUTO_SLOT)
                if (f.isFile) lifecycleScope.launch {
                    val ok = withContext(Dispatchers.IO) { retroView?.unserializeState(f.readBytes()) == true }
                    if (ok) showToast("Weitergespielt, wo du aufgehört hast")
                }
            }
        }
        if (frames % 120 == 0) Log.i(TAG, "Bilder: $frames (${core.id})")
    }

    private fun describe(code: Int): String = when (code) {
        GLRetroView.ERROR_LOAD_LIBRARY -> "Der Kern ${core.name} konnte nicht geladen werden. In den Einstellungen neu herunterladen oder einen anderen Kern wählen."
        GLRetroView.ERROR_LOAD_GAME -> "${core.name} konnte das Spiel nicht laden. Ist die Datei vollständig" +
            (if (system == GameSystem.N3DS) " und entschlüsselt (3DS-Spiele müssen entschlüsselt sein)" else "") + "?"
        GLRetroView.ERROR_GL_NOT_COMPATIBLE -> "Die Grafik dieses Handys reicht für ${core.name} nicht aus (OpenGL ES 3)."
        GLRetroView.ERROR_SERIALIZATION -> "Der Spielstand konnte nicht geladen werden."
        else -> "${core.name} ist mit einem Fehler beendet worden ($code)."
    }

    // ---------- saving ----------

    private fun base() = source.nameWithoutExtension

    private fun sramFile() = File(Dirs.saves(system), "${base()}.srm")

    private fun stateFile(slot: String) = File(Dirs.states(system), "${base()}.state.$slot")

    /** Battery save (SRAM) – for cores that keep it in memory; others write their own files to the saves folder. */
    private fun saveSram() {
        val view = retroView ?: return
        if (!running) return
        try {
            val data = view.serializeSRAM(useEmulationThread = false)
            if (data.isNotEmpty()) sramFile().writeBytes(data)
        } catch (e: Exception) {
            Log.w(TAG, "SRAM nicht gespeichert", e)
        }
    }

    private fun saveState(slot: String, useEmulationThread: Boolean): Boolean {
        val view = retroView ?: return false
        if (!running) return false
        return try {
            val data = view.serializeState(useEmulationThread)
            if (data.isEmpty()) return false
            stateFile(slot).writeBytes(data)
            true
        } catch (e: Exception) {
            Log.w(TAG, "Spielstand nicht gespeichert", e)
            false
        }
    }

    override fun onPause() {
        // The emulation is already paused here (LibretroDroid follows the lifecycle): read directly.
        saveSram()
        if (settings.autoResume && !system.bigStates) saveState(AUTO_SLOT, useEmulationThread = false)
        super.onPause()
    }

    // ---------- menu ----------

    private fun toggleMenu() {
        if (error != null) {
            finish()
            return
        }
        menuOpen = !menuOpen
        setPaused(menuOpen)
    }

    private fun setPaused(paused: Boolean) {
        val view = retroView ?: return
        // Without new frames the core stands still; audio off so the buffer does not stutter.
        view.renderMode = if (paused) android.opengl.GLSurfaceView.RENDERMODE_WHEN_DIRTY else android.opengl.GLSurfaceView.RENDERMODE_CONTINUOUSLY
        view.audioEnabled = !paused
    }

    private fun quickSave(slot: Int) {
        lifecycleScope.launch {
            val ok = withContext(Dispatchers.IO) { saveState("$slot", useEmulationThread = true) }
            showToast(if (ok) "Gespeichert in Platz $slot" else "Speichern nicht möglich")
        }
    }

    private fun quickLoad(slot: Int) {
        val f = stateFile("$slot")
        if (!f.isFile) {
            showToast("Platz $slot ist leer")
            return
        }
        lifecycleScope.launch {
            val ok = withContext(Dispatchers.IO) { retroView?.unserializeState(f.readBytes()) == true }
            showToast(if (ok) "Platz $slot geladen" else "Laden nicht möglich")
        }
    }

    private fun showToast(text: String) {
        toast = text
    }

    /** Hands the game to another installed emulator (e.g. when no core here can run it). */
    private fun openElsewhere() {
        try {
            val uri = FileProvider.getUriForFile(this, "$packageName.files", source)
            startActivity(
                Intent.createChooser(
                    Intent(Intent.ACTION_VIEW).setDataAndType(uri, "application/octet-stream").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION),
                    "Mit anderer App öffnen",
                )
            )
        } catch (e: Exception) {
            showToast("Keine passende App gefunden")
        }
    }

    // ---------- controllers ----------

    private val padInput = object : PadInput {
        override fun key(keyCode: Int, pressed: Boolean) {
            retroView?.sendKeyEvent(if (pressed) KeyEvent.ACTION_DOWN else KeyEvent.ACTION_UP, keyCode)
        }

        override fun dpad(x: Float, y: Float) {
            retroView?.sendMotionEvent(GLRetroView.MOTION_SOURCE_DPAD, x, y)
        }

        override fun analog(x: Float, y: Float) {
            retroView?.sendMotionEvent(GLRetroView.MOTION_SOURCE_ANALOG_LEFT, x, y)
        }

        override fun analogRight(x: Float, y: Float) {
            retroView?.sendMotionEvent(GLRetroView.MOTION_SOURCE_ANALOG_RIGHT, x, y)
        }
    }

    private fun isGamepad(event: KeyEvent): Boolean {
        val src = event.source
        return src and InputDevice.SOURCE_GAMEPAD == InputDevice.SOURCE_GAMEPAD ||
            src and InputDevice.SOURCE_JOYSTICK == InputDevice.SOURCE_JOYSTICK ||
            (src and InputDevice.SOURCE_DPAD == InputDevice.SOURCE_DPAD && event.keyCode in KeyEvent.KEYCODE_DPAD_UP..KeyEvent.KEYCODE_DPAD_RIGHT)
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val view = retroView
        if (view != null && !menuOpen && isGamepad(event) && event.keyCode != KeyEvent.KEYCODE_BACK) {
            if (event.keyCode == KeyEvent.KEYCODE_BUTTON_MODE) {
                if (event.action == KeyEvent.ACTION_UP) toggleMenu()
                return true
            }
            if (event.repeatCount == 0) view.sendKeyEvent(event.action, event.keyCode)
            // A controller is used: the on-screen controls get out of the way.
            if (showControls && event.action == KeyEvent.ACTION_DOWN) showControls = false
            return true
        }
        return super.dispatchKeyEvent(event)
    }

    override fun dispatchGenericMotionEvent(event: MotionEvent): Boolean {
        val view = retroView
        if (view != null && event.source and InputDevice.SOURCE_JOYSTICK == InputDevice.SOURCE_JOYSTICK) {
            view.sendMotionEvent(GLRetroView.MOTION_SOURCE_DPAD, event.getAxisValue(MotionEvent.AXIS_HAT_X), event.getAxisValue(MotionEvent.AXIS_HAT_Y))
            view.sendMotionEvent(GLRetroView.MOTION_SOURCE_ANALOG_LEFT, event.getAxisValue(MotionEvent.AXIS_X), event.getAxisValue(MotionEvent.AXIS_Y))
            view.sendMotionEvent(GLRetroView.MOTION_SOURCE_ANALOG_RIGHT, event.getAxisValue(MotionEvent.AXIS_Z), event.getAxisValue(MotionEvent.AXIS_RZ))
            // Many controllers report L2/R2 only as analog triggers: pressed beyond half way = button down.
            trigger(0, KeyEvent.KEYCODE_BUTTON_L2, maxOf(event.getAxisValue(MotionEvent.AXIS_LTRIGGER), event.getAxisValue(MotionEvent.AXIS_BRAKE)))
            trigger(1, KeyEvent.KEYCODE_BUTTON_R2, maxOf(event.getAxisValue(MotionEvent.AXIS_RTRIGGER), event.getAxisValue(MotionEvent.AXIS_GAS)))
            return true
        }
        return super.dispatchGenericMotionEvent(event)
    }

    private val triggerDown = BooleanArray(2)

    private fun trigger(index: Int, keyCode: Int, value: Float) {
        val down = if (triggerDown[index]) value > 0.3f else value > 0.5f
        if (down == triggerDown[index]) return
        triggerDown[index] = down
        retroView?.sendKeyEvent(if (down) KeyEvent.ACTION_DOWN else KeyEvent.ACTION_UP, keyCode)
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        portrait = newConfig.orientation != Configuration.ORIENTATION_LANDSCAPE
        applyLayout()
    }

    private fun vibrate(amplitude: Int) {
        if (!settings.haptics) return
        try {
            getSystemService(Vibrator::class.java)?.vibrate(VibrationEffect.createOneShot(40, amplitude))
        } catch (_: Exception) {
        }
    }

    // ---------- UI over the game ----------

    @Composable
    private fun Overlay() {
        if (::system.isInitialized) {
            GamePadOverlay(
                pad = pad,
                portrait = portrait,
                opacity = settings.padOpacity,
                scale = settings.padScale,
                haptics = settings.haptics,
                showControls = showControls && error == null && status == null,
                input = padInput,
                onMenu = { toggleMenu() },
            )
        }
        status?.let { text ->
            Column(
                Modifier.fillMaxSize().background(Color.Black).padding(32.dp),
                verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(text, color = Color.White, textAlign = TextAlign.Center)
                progress?.let { p ->
                    LinearProgressIndicator(progress = { p }, modifier = Modifier.padding(top = 16.dp).width(240.dp))
                    Text("${(p * 100).toInt()} %", color = Color.Gray, fontSize = 12.sp, modifier = Modifier.padding(top = 6.dp))
                }
            }
        }
        error?.let { text -> ErrorPanel(text) }
        if (menuOpen) Menu()
        toast?.let { text ->
            LaunchedEffect(text) {
                delay(1800)
                toast = null
            }
            Box(Modifier.fillMaxSize().padding(top = 48.dp), contentAlignment = Alignment.TopCenter) {
                Text(
                    text, color = Color.White, fontSize = 14.sp,
                    modifier = Modifier.background(Color.Black.copy(alpha = 0.75f), RoundedCornerShape(16.dp)).padding(horizontal = 14.dp, vertical = 8.dp),
                )
            }
        }
    }

    @Composable
    private fun ErrorPanel(text: String) {
        Column(
            Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.92f)).padding(28.dp),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text("Das hat nicht geklappt", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 18.sp)
            Text(text, color = Color.White.copy(alpha = 0.85f), textAlign = TextAlign.Center, modifier = Modifier.padding(vertical = 14.dp))
            Button(onClick = { finish() }) { Text("Zurück") }
            if (::source.isInitialized) TextButton(onClick = { openElsewhere() }) { Text("Mit anderer App öffnen") }
        }
    }

    @Composable
    private fun Menu() {
        Box(
            Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.7f)).clickable { toggleMenu() },
            contentAlignment = Alignment.Center,
        ) {
            Column(
                Modifier.padding(24.dp).background(MaterialTheme.colorScheme.surface, RoundedCornerShape(20.dp))
                    // Taps on the panel itself must not close the menu.
                    .pointerInput(Unit) { detectTapGestures { } }
                    .padding(20.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(source.nameWithoutExtension, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurface)
                Text("${system.label} · ${core.name}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Button(onClick = { toggleMenu() }, modifier = Modifier.fillMaxWidth()) { Text("Weiterspielen") }
                for (slot in 1..3) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = { quickSave(slot) }, modifier = Modifier.weight(1f)) { Text("Speichern $slot") }
                        OutlinedButton(onClick = { quickLoad(slot); toggleMenu() }, modifier = Modifier.weight(1f)) { Text("Laden $slot") }
                    }
                }
                OutlinedButton(onClick = {
                    speed = when (speed) { 1 -> 2; 2 -> 4; else -> 1 }
                    retroView?.frameSpeed = speed
                }, modifier = Modifier.fillMaxWidth()) { Text(if (speed == 1) "Vorspulen: aus" else "Vorspulen: ${speed}×") }
                OutlinedButton(onClick = { showControls = !showControls }, modifier = Modifier.fillMaxWidth()) {
                    Text(if (showControls) "Steuerung ausblenden" else "Steuerung einblenden")
                }
                if (system == GameSystem.WII) {
                    OutlinedButton(onClick = { nextWiiController() }, modifier = Modifier.fillMaxWidth()) {
                        Text("Wii-Steuerung: ${WiiController.entries.first { it.pad == pad }.label}")
                    }
                }
                OutlinedButton(onClick = { retroView?.reset(); toggleMenu() }, modifier = Modifier.fillMaxWidth()) { Text("Neu starten") }
                TextButton(onClick = { finish() }, modifier = Modifier.fillMaxWidth()) { Text("Spiel beenden") }
            }
        }
    }
}

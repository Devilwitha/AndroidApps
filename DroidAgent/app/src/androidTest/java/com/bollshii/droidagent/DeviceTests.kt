package com.bollshii.droidagent

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.net.Uri
import android.os.SystemClock
import android.util.Base64
import androidx.test.core.app.ActivityScenario
import com.bollshii.droidagent.agent.ImageData
import com.bollshii.droidagent.agent.Images
import com.bollshii.droidagent.agent.RemoteControlService
import java.net.Socket
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.anthropic.errors.AnthropicServiceException
import com.anthropic.models.beta.messages.BetaToolUnion
import com.bollshii.droidagent.agent.AgentEngine
import com.bollshii.droidagent.agent.AgentTools
import com.bollshii.droidagent.agent.AgentUi
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
private val ctx get() = instrumentation.targetContext

/** Saves a bitmap where the Android Gradle plugin collects additional test output (pulled into the build folder). */
private fun saveScreenshot(name: String, bitmap: Bitmap) {
    val dir = InstrumentationRegistry.getArguments().getString("additionalTestOutputDir")?.let { File(it) }
        ?: File(ctx.externalMediaDirs.first(), "additional_test_output")
    dir.mkdirs()
    File(dir, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
}

private fun freshSettings(): AppSettings = AppSettings(ctx).apply {
    workDir = File(ctx.filesDir, "agent-test").apply { mkdirs() }.path
    useRoot = false
    askBeforeChanges = false
}

@RunWith(AndroidJUnit4::class)
class ToolsTest {
    private val settings = freshSettings()
    private val tools = AgentTools(ctx, settings)

    private fun run(name: String, json: String) = runBlocking { tools.execute(name, JSONObject(json)) }

    private fun ok(name: String, json: String): String {
        val r = run(name, json)
        assertFalse("$name lieferte Fehler: ${r.text}", r.isError)
        return r.text
    }

    @Test
    fun fileRoundTrip() {
        ok("write_file", """{"path":"notiz.txt","content":"hello\nworld"}""")
        assertTrue(ok("read_file", """{"path":"notiz.txt"}""").contains("hello"))
        ok("edit_file", """{"path":"notiz.txt","old_string":"hello","new_string":"hallo"}""")
        assertEquals("hallo\nworld", File(settings.workDir, "notiz.txt").readText())
        assertTrue(ok("list_directory", """{"path":"."}""").contains("notiz.txt"))
        assertTrue(ok("search_files", """{"path":".","content_regex":"hallo"}""").contains("notiz.txt"))
        ok("create_directory", """{"path":"ordner/unter"}""")
        ok("copy_path", """{"source":"notiz.txt","destination":"ordner/kopie.txt"}""")
        ok("move_path", """{"source":"ordner/kopie.txt","destination":"ordner/unter/verschoben.txt"}""")
        assertTrue(File(settings.workDir, "ordner/unter/verschoben.txt").exists())
        assertTrue(ok("file_info", """{"path":"notiz.txt"}""").contains("Datei"))
        ok("delete_path", """{"path":"ordner"}""")
        assertFalse(File(settings.workDir, "ordner").exists())
    }

    @Test
    fun invalidInputIsReportedAsError() {
        assertTrue(run("write_file", """{"content":"x"}""").isError)
        assertTrue(run("read_file", """{"path":"gibt-es-nicht.txt"}""").isError)
        assertTrue(run("unbekannt", "{}").isError)
        assertTrue(run("delete_path", """{"path":"/"}""").isError)
    }

    @Test
    fun shellLogcatDeviceApps() {
        val shell = ok("run_shell", """{"command":"echo droidagent-ok && getprop ro.build.version.sdk"}""")
        assertTrue(shell, shell.contains("droidagent-ok") && shell.contains("Exit-Code: 0"))
        ok("read_logcat", """{"lines":50,"priority":"I"}""")
        assertTrue(ok("device_info", "{}").contains("Android"))
        assertTrue(ok("list_apps", """{"include_system":true,"query":"droidagent"}""").contains("com.bollshii.droidagent"))
        assertTrue(ok("device_control", """{"action":"get_volume"}""").contains("music"))
    }

    @Test
    fun toolSchemasBuildWithSdk() {
        val unions = tools.defs.map { BetaToolUnion.ofBetaTool(it.toBeta()) }
        assertEquals(tools.defs.size, unions.size)
    }
}

@RunWith(AndroidJUnit4::class)
class ApiTest {
    private class CollectingUi : AgentUi {
        val text = StringBuilder()
        override fun assistantTurnStarted() {}
        override fun textDelta(text: String) {
            this.text.append(text)
        }
        override fun thinkingDelta(text: String) {}
        override fun toolStarted(id: String, name: String, summary: String, input: JSONObject?) {}
        override fun toolFinished(id: String, output: String, isError: Boolean) {}
        override fun notice(text: String) {}
        override suspend fun approve(name: String, summary: String, details: String) = true
    }

    /** Proves the Anthropic SDK (OkHttp, Jackson) works on Android: an invalid key must come back as HTTP 401. */
    @Test
    fun invalidKeyIsRejectedByApi() = runBlocking {
        assertEquals("Der API-Key ist ungültig.", ApiKeyLogin.validate("sk-ant-api03-invalid-key-for-ci-test-0000000000"))
    }

    @Test
    fun agentLoopReachesApi() = runBlocking {
        val settings = freshSettings()
        val previous = settings.apiKey
        settings.apiKey = "sk-ant-api03-invalid-key-for-ci-test-0000000000"
        try {
            AgentEngine(AgentTools(ctx, settings), settings).run("Hallo", CollectingUi())
            throw AssertionError("Erwartet: 401 vom API-Server")
        } catch (e: AnthropicServiceException) {
            assertEquals(401, e.statusCode())
        } finally {
            settings.apiKey = previous
        }
    }

    /** A request with an image: the SDK must serialize the image block on Android (then 401 for the invalid key). */
    @Test
    fun imageRequestReachesApi() = runBlocking {
        val settings = freshSettings()
        val previous = settings.apiKey
        settings.apiKey = "sk-ant-api03-invalid-key-for-ci-test-0000000000"
        try {
            AgentEngine(AgentTools(ctx, settings), settings).run("Was zeigt das Bild?", CollectingUi(), false, listOf(ImageData("image/png", TINY_PNG)))
            throw AssertionError("Erwartet: 401 vom API-Server")
        } catch (e: AnthropicServiceException) {
            assertEquals(401, e.statusCode())
        } finally {
            settings.apiKey = previous
        }
    }

    /** Full end-to-end run with the real model; only when CI passes an API key (secret ANTHROPIC_API_KEY). */
    @Test
    fun realAgentCreatesFile() {
        val key = InstrumentationRegistry.getArguments().getString("apiKey").orEmpty()
        assumeTrue("Kein API-Key übergeben – übersprungen", key.startsWith("sk-ant-"))
        val settings = freshSettings()
        settings.apiKey = key
        settings.effort = "low"
        val target = File(settings.workDir, "ci_test.txt").apply { delete() }
        val ui = CollectingUi()
        runBlocking {
            withTimeout(300_000) {
                AgentEngine(AgentTools(ctx, settings), settings).run(
                    "Erstelle im Arbeitsordner die Datei ci_test.txt mit genau dem Inhalt OK. Antworte danach nur mit FERTIG.",
                    ui,
                )
            }
        }
        settings.apiKey = ""
        assertTrue("Datei wurde nicht erstellt. Antwort: ${ui.text}", target.exists())
        assertTrue(target.readText().contains("OK"))
    }
}

/** 1 x 1 red pixel. */
private const val TINY_PNG = "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mP8z8DwHwAFBQIAX8jx0gAAAABJRU5ErkJggg=="

@RunWith(AndroidJUnit4::class)
class ImagesTest {
    /** A large image with transparency: scaled to 1568 px, JPEG, transparent parts white, small preview. */
    @Test
    fun loadScalesAndEncodes() {
        val src = Bitmap.createBitmap(3000, 2000, Bitmap.Config.ARGB_8888)
        Canvas(src).drawRect(1500f, 0f, 3000f, 2000f, android.graphics.Paint().apply { color = android.graphics.Color.BLUE })
        val file = File(ctx.cacheDir, "bild-test.png")
        file.outputStream().use { src.compress(Bitmap.CompressFormat.PNG, 100, it) }
        val a = Images.load(ctx, Uri.fromFile(file))
        assertEquals("image/jpeg", a.data.mediaType)
        val bytes = Base64.decode(a.data.base64, Base64.DEFAULT)
        val out = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
        assertEquals(1568, out.width)
        assertEquals(1045, out.height)
        val left = out.getPixel(100, 500)
        val right = out.getPixel(1400, 500)
        assertTrue("transparent soll weiß werden: ${Integer.toHexString(left)}", android.graphics.Color.red(left) > 240 && android.graphics.Color.blue(left) > 240)
        assertTrue("blau erwartet: ${Integer.toHexString(right)}", android.graphics.Color.blue(right) > 200 && android.graphics.Color.red(right) < 40)
        assertTrue(maxOf(a.preview.width, a.preview.height) <= 360)
        file.delete()
    }
}

@RunWith(AndroidJUnit4::class)
class RemoteControlTest {
    private fun waitFor(ms: Long, ok: () -> Boolean): Boolean {
        val end = SystemClock.uptimeMillis() + ms
        while (SystemClock.uptimeMillis() < end) {
            if (ok()) return true
            Thread.sleep(100)
        }
        return ok()
    }

    /** The foreground service (type specialUse) starts and offers DroidAgent's tools to the remote sessions. */
    @Test
    fun serviceServesTools() {
        val scenario = ActivityScenario.launch(MainActivity::class.java)
        val settings = AppSettings(ctx)
        try {
            RemoteControlService.resume(ctx)
            assertTrue("Dienst startet nicht: ${RemoteControlService.status}", waitFor(10_000) { RemoteControlService.running })
            var body = ""
            val ok = waitFor(10_000) {
                // A plain socket: the app itself may not use cleartext HTTP (Claude Code in Termux is not affected).
                body = try {
                    val json = JSONObject().put("jsonrpc", "2.0").put("id", 1).put("method", "tools/list").toString().toByteArray()
                    Socket("127.0.0.1", settings.remotePort).use { s ->
                        s.soTimeout = 5_000
                        val head = "POST /mcp/${settings.remoteToken} HTTP/1.1\r\nHost: 127.0.0.1\r\nContent-Type: application/json\r\n" +
                            "Accept: application/json, text/event-stream\r\nContent-Length: ${json.size}\r\nConnection: close\r\n\r\n"
                        s.getOutputStream().apply { write(head.toByteArray() + json); flush() }
                        s.getInputStream().bufferedReader().readText()
                    }
                } catch (e: Exception) {
                    "${e.javaClass.simpleName}: ${e.message} (Port ${settings.remotePort})"
                }
                body.contains("read_logcat")
            }
            assertTrue("Werkzeuge nicht erreichbar: $body", ok && body.contains("adb_shell"))
        } finally {
            RemoteControlService.stop(ctx)
            assertTrue("Dienst endet nicht", waitFor(30_000) { !RemoteControlService.running })
            scenario.close()
        }
    }
}

@RunWith(AndroidJUnit4::class)
class UiTest {
    @get:Rule
    val rule = createAndroidComposeRule<MainActivity>()

    private fun tab(label: String) = rule.onNode(hasText(label) and hasClickAction())

    private fun screenshot(name: String) {
        rule.waitForIdle()
        Thread.sleep(800)
        instrumentation.uiAutomation.takeScreenshot()?.let { saveScreenshot(name, it) }
    }

    @Test
    fun allTabsRender() {
        tab("Einstellungen").performClick()
        rule.onNodeWithText("Claude-Anbindung").assertExists()
        rule.onNodeWithText("API-Key (Guthaben)").performClick()
        rule.onNodeWithText("Mit Claude-Konto anmelden", substring = true).assertExists()
        screenshot("1-einstellungen-api")
        rule.onNodeWithText("Claude-Abo").performClick()
        rule.onNodeWithText("Claude Code installieren").assertExists()
        rule.onNodeWithText("Remote-Sitzung starten").assertExists()
        screenshot("1-einstellungen")

        tab("Dateien").performClick()
        rule.onNodeWithContentDescription("Hoch").assertExists()
        screenshot("2-dateien")

        tab("Agent").performClick()
        rule.onNodeWithText("Willkommen bei", substring = true).assertExists()
        screenshot("3-agent")

        rule.onNodeWithContentDescription("Bild anhängen").performClick()
        rule.onNodeWithText("Bilder aus der Galerie").assertExists()
        rule.onNodeWithText("Foto aufnehmen").assertExists()
        screenshot("4-bild-anhaengen")
        instrumentation.sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK)

        // Saved chats in the side panel: two examples, then switch to the first one.
        val session = ctx.chatSession
        val ids = mutableListOf<String>()
        instrumentation.runOnMainSync {
            session.newChat()
            session.items += com.bollshii.droidagent.agent.ChatItem.User("Wie voll ist mein Speicher?")
            ids += session.chatId
            session.newChat()
            session.items += com.bollshii.droidagent.agent.ChatItem.User("Analysiere die letzten Fehler im Systemlog")
            ids += session.chatId
            session.newChat()
        }
        rule.waitUntil(5_000) { session.chats.count { it.id in ids } == 2 }
        rule.onNodeWithContentDescription("Chats").performClick()
        rule.onNodeWithText("Neuer Chat").assertExists()
        rule.onNodeWithText("Wie voll ist mein Speicher?").assertExists()
        screenshot("5-chats")
        rule.onNodeWithText("Wie voll ist mein Speicher?").performClick()
        rule.waitUntil(5_000) { session.chatId == ids[0] }
        rule.onNodeWithText("> Wie voll ist mein Speicher?", substring = true).assertExists() // in the transcript
        screenshot("6-chat-gewechselt")
        instrumentation.runOnMainSync { ids.forEach { session.deleteChat(it) } }
    }

    @Test
    fun renderLauncherIcon() {
        val icon = ctx.packageManager.getApplicationIcon(ctx.packageName)
        val bmp = Bitmap.createBitmap(432, 432, Bitmap.Config.ARGB_8888)
        icon.setBounds(0, 0, 432, 432)
        icon.draw(Canvas(bmp))
        saveScreenshot("icon", bmp)
    }
}

package com.bollshii.droidagent

import android.graphics.Bitmap
import android.graphics.Canvas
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
        screenshot("1-einstellungen")

        tab("Dateien").performClick()
        rule.onNodeWithContentDescription("Hoch").assertExists()
        screenshot("2-dateien")

        tab("Agent").performClick()
        rule.onNodeWithText("Willkommen bei", substring = true).assertExists()
        screenshot("3-agent")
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

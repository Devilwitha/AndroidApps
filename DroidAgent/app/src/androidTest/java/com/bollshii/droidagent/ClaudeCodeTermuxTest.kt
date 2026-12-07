package com.bollshii.droidagent

import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.bollshii.droidagent.agent.AgentTools
import com.bollshii.droidagent.agent.AgentUi
import com.bollshii.droidagent.agent.ClaudeCode
import com.bollshii.droidagent.agent.ClaudeCodeEngine
import com.bollshii.droidagent.agent.ClaudeCodeError
import com.bollshii.droidagent.agent.Termux
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * Claude Code in Termux (Ubuntu via proot-distro), driven by DroidAgent – without a sign-in. Runs only in the
 * workflow "Claude Code in Termux prüfen", which installs Termux and Claude Code first (instrumentation argument
 * claudeCodeTermux=true). Checks: start through Termux RUN_COMMAND, connection back to DroidAgent, MCP tools
 * connected, the files in ~/.droidagent are visible inside Ubuntu, and "not signed in" is reported clearly.
 */
@RunWith(AndroidJUnit4::class)
class ClaudeCodeTermuxTest {
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val ctx get() = instrumentation.targetContext

    private fun shell(cmd: String): String =
        instrumentation.uiAutomation.executeShellCommand(cmd).let { pfd ->
            android.os.ParcelFileDescriptor.AutoCloseInputStream(pfd).bufferedReader().readText()
        }

    private fun report(text: String) {
        val dir = InstrumentationRegistry.getArguments().getString("additionalTestOutputDir")?.let { File(it) }
            ?: File(ctx.externalMediaDirs.first(), "additional_test_output")
        dir.mkdirs()
        File(dir, "claude-code-termux.txt").appendText(text + "\n")
        android.util.Log.i("ClaudeCodeTermuxTest", text)
    }

    private class RecordingUi : AgentUi {
        val events = java.util.Collections.synchronizedList(mutableListOf<String>())
        override fun assistantTurnStarted() { events += "turn" }
        override fun textDelta(text: String) { events += "text:$text" }
        override fun thinkingDelta(text: String) {}
        override fun toolStarted(id: String, name: String, summary: String, input: JSONObject?) { events += "tool:$name" }
        override fun toolFinished(id: String, output: String, isError: Boolean) { events += "done:$isError" }
        override fun notice(text: String) { events += "notice:$text" }
        override suspend fun approve(name: String, summary: String, details: String) = true
    }

    @Test
    fun claudeCodeRunsInTermux() = runBlocking {
        assumeTrue("nur im Workflow mit Termux", InstrumentationRegistry.getArguments().getString("claudeCodeTermux") == "true")
        shell("pm grant ${ctx.packageName} com.termux.permission.RUN_COMMAND")
        // In the foreground, like when the user taps in the app (Termux is started from DroidAgent).
        val scenario = ActivityScenario.launch(MainActivity::class.java)
        val settings = AppSettings(ctx).apply {
            backend = AppSettings.BACKEND_PLAN
            claudeCommand = ClaudeCode.DEFAULT_COMMAND
            askBeforeChanges = false
            useRoot = false
            model = "claude-haiku-5-5"
            effort = "low"
        }

        val status = ClaudeCode.status(ctx, settings.claudeCommand)
        report("== Status ==\n${status.text}")
        assertFalse("ohne Anmeldung darf er nicht angemeldet sein: ${status.text}", status.signedIn)
        assertTrue("Version fehlt: ${status.text}", status.text.contains("Claude Code"))
        assertTrue("Anmeldestatus nicht erkannt: ${status.text}", status.text.contains("nicht angemeldet"))

        val engine = ClaudeCodeEngine(ctx, AgentTools(ctx, settings), settings)
        val ui = RecordingUi()
        val error = try {
            withTimeout(240_000) { engine.run("hallo", ui) }
            null
        } catch (e: ClaudeCodeError) {
            e.message
        }
        report("== Anfrage ==\nFehler: $error\nEreignisse: ${ui.events}")
        engine.reset()

        // Remote Control: remote.sh writes the configuration inside Ubuntu and changes into that folder (checked with
        // pwd instead of claude); without a sign-in Remote Control itself says so.
        val url = "http://127.0.0.1:1/mcp/test"
        val where = Termux.run(ctx, ClaudeCode.remoteArgs(ctx, settings, url, "proot-distro login ubuntu --bind ${ClaudeCode.TERMUX_DIR} -- /bin/sh -c pwd"), 300)
        report("== Remote: Ordner ==\n${where.stdout}${where.stderr}")
        val dir = ClaudeCode.REMOTE_DIR
        val files = Termux.run(ctx, arrayOf("-c", "proot-distro login ubuntu -- sh -c 'cat $dir/.mcp.json; head -n 2 $dir/CLAUDE.md; cat $dir.settings.json'"), 120)
        report("== Remote: Dateien ==\n${files.stdout}${files.stderr}")
        val rc = Termux.run(ctx, ClaudeCode.remoteArgs(ctx, settings, url), 300)
        val rcOut = rc.stdout + rc.stderr
        report("== Remote Control ohne Anmeldung ==\n$rcOut")
        scenario.close()
        assertTrue("remote.sh lief nicht im Sitzungsordner: ${where.stdout}", where.stdout.lines().any { it.trim() == ClaudeCode.REMOTE_DIR })
        // JSON writes "/" as "\/": check the address without slashes.
        assertTrue("Konfiguration fehlt: ${files.stdout}", files.stdout.contains("127.0.0.1:1") && files.stdout.contains("DroidAgent") && files.stdout.contains("enableAllProjectMcpServers"))
        assertTrue("Remote Control hat nicht geantwortet: $rcOut", rcOut.contains("logged in", true) && rcOut.contains("Remote Control"))
        assertTrue("erwartet: nicht angemeldet, war: $error", error?.contains("nicht angemeldet") == true)
        assertTrue("DroidAgent-Werkzeuge nicht verbunden: ${ui.events}", ui.events.none { it.contains("nicht verbunden") })
        assertTrue("Claude Codes englische Fehlermeldung im Chat: ${ui.events}", ui.events.none { it.startsWith("text:") })
    }
}

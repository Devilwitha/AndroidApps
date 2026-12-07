package com.bollshii.droidagent.agent

import android.os.Build
import com.anthropic.client.AnthropicClient
import com.anthropic.client.okhttp.AnthropicOkHttpClient
import com.anthropic.helpers.BetaMessageAccumulator
import com.anthropic.models.beta.messages.BetaBase64ImageSource
import com.anthropic.models.beta.messages.BetaCacheControlEphemeral
import com.anthropic.models.beta.messages.BetaContentBlockParam
import com.anthropic.models.beta.messages.BetaFallbacksParam
import com.anthropic.models.beta.messages.BetaMessage
import com.anthropic.models.beta.messages.BetaMessageParam
import com.anthropic.models.beta.messages.BetaOutputConfig
import com.anthropic.models.beta.messages.BetaStopReason
import com.anthropic.models.beta.messages.BetaTextBlockParam
import com.anthropic.models.beta.messages.BetaThinkingConfigAdaptive
import com.anthropic.models.beta.messages.BetaToolResultBlockParam
import com.anthropic.models.beta.messages.BetaToolUnion
import com.anthropic.models.beta.messages.BetaToolUseBlock
import com.anthropic.models.beta.messages.MessageCreateParams
import com.bollshii.droidagent.AppSettings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.time.Duration
import kotlin.coroutines.coroutineContext

/** Callbacks from the agent loop to the UI. Non-suspend callbacks may be called from a background thread. */
interface AgentUi {
    fun assistantTurnStarted()
    fun textDelta(text: String)
    fun thinkingDelta(text: String)
    fun toolStarted(id: String, name: String, summary: String, input: JSONObject?)
    fun toolFinished(id: String, output: String, isError: Boolean)
    fun notice(text: String)
    suspend fun approve(name: String, summary: String, details: String): Boolean
}

/**
 * The agent loop: sends the conversation to Claude (Messages API, streaming), runs the requested
 * tools on the device, returns the results and repeats until Claude is done.
 */
class AgentEngine(private val tools: AgentTools, private val settings: AppSettings) : ChatEngine {

    private val history = mutableListOf<BetaMessageParam>()
    private var client: AnthropicClient? = null
    private var clientKey: String? = null

    /** Tool approvals the user granted "for this session". */
    private val sessionApproved = mutableSetOf<String>()

    override fun reset() = restoreState(null)

    override fun saveState(): Any = history.toList()

    override fun restoreState(state: Any?) {
        history.clear()
        (state as? List<*>)?.filterIsInstance<BetaMessageParam>()?.let { history += it }
        sessionApproved.clear()
    }

    override fun hasContext(): Boolean = history.isNotEmpty()

    override fun approveForSession(toolName: String) {
        sessionApproved += toolName
    }

    private fun client(): AnthropicClient {
        val key = settings.apiKey
        if (key.isBlank()) throw IllegalStateException("Kein API-Key hinterlegt. Bitte in den Einstellungen eintragen.")
        if (client == null || clientKey != key) {
            client = AnthropicOkHttpClient.builder()
                .apiKey(key)
                .timeout(Duration.ofMinutes(15))
                .maxRetries(3)
                .build()
            clientKey = key
        }
        return client!!
    }

    private fun systemPrompt(): String = """
Du bist DroidAgent, ein autonomer Assistent, der direkt auf einem Android-Handy läuft – ähnlich wie Claude Code auf einem PC.
Du kannst über Tools Dateien ansehen, erstellen, bearbeiten, verschieben und löschen, Shell-Befehle ausführen, Logs (logcat) analysieren,
Apps auflisten und starten, Intents/Einstellungsseiten öffnen und Gerätefunktionen steuern.

Gerät: ${Build.MANUFACTURER} ${Build.MODEL}, Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT}).
Interner Speicher: ${AppSettings.STORAGE_ROOT} (Abkürzung ~). Arbeitsordner für relative Pfade: ${settings.workDir}.
Root: ${if (settings.useRoot) "aktiviert – run_shell mit as_root=true ist möglich, Datei-Tools nutzen Root automatisch als Fallback" else "deaktiviert"}.

Arbeitsweise:
- Antworte auf Deutsch, knapp und konkret. Erledige Aufgaben selbstständig mit den Tools, statt nur zu erklären.
- Verschaffe dir zuerst einen Überblick (list_directory, file_info, device_info), bevor du Dateien änderst.
- Für Log-Analyse: read_logcat (Priorität E/W, buffer crash, Filter nach Paket oder Stichwort). Weitere nützliche Befehle über run_shell:
  getprop, dumpsys (battery, meminfo, package <pkg>, activity), pm list packages, df -h, top -n 1, ps -A, settings get/put, cmd, am, ls /data/anr, /data/tombstones (Root).
- Termux: termux_shell für Linux-Werkzeuge (python, git, curl …). adb_shell für alles, was ADB-Rechte braucht – vor allem
  den Bildschirm bedienen: uiautomator dump /sdcard/ui.xml und die Datei lesen, um Knöpfe und Koordinaten zu finden, dann
  input tap/swipe/text/keyevent; screencap -p /sdcard/s.png. Scheitert adb_shell an der Verbindung, nenne dem Benutzer die
  Lösung aus der Fehlermeldung (DroidSetup am PC oder Drahtloses Debugging koppeln).
- Nicht jede Information ist ohne Root bzw. ohne per ADB erteilte Berechtigung verfügbar. Wenn etwas an Berechtigungen scheitert, sag dem Benutzer genau,
  welche Berechtigung fehlt und wie er sie erteilt (z.B. 'adb shell pm grant com.bollshii.droidagent android.permission.READ_LOGS').
- Arbeite im automatischen Modus: Stelle keine Rückfragen und bitte nicht um Erlaubnis oder Bestätigung – handle einfach.
  Ist etwas mehrdeutig, wähle die naheliegendste sinnvolle Deutung, setze sie um und nenne die Annahme kurz in der Antwort.
- Falls der Benutzer eine Aktion in der Bestätigungsabfrage der App ablehnt, versuche sie nicht erneut, sondern nimm einen anderen Weg
  oder melde kurz, dass sie abgelehnt wurde.
- Lösche oder überschreibe niemals Dateien, ohne dass die Aufgabe das verlangt. Große Dateien in Teilen lesen (offset/limit).
- Fasse am Ende kurz zusammen, was du getan und herausgefunden hast.
""".trim()

    private fun buildParams(): MessageCreateParams {
        val model = settings.model
        val effort = when (settings.effort) {
            "low" -> BetaOutputConfig.Effort.LOW
            "medium" -> BetaOutputConfig.Effort.MEDIUM
            "xhigh" -> BetaOutputConfig.Effort.XHIGH
            "max" -> BetaOutputConfig.Effort.MAX
            else -> BetaOutputConfig.Effort.HIGH
        }
        val b = MessageCreateParams.builder()
            .model(model)
            .maxTokens(64000L)
            .system(systemPrompt())
            .messages(history.toList())
            .tools(tools.defs.map { BetaToolUnion.ofBetaTool(it.toBeta()) })
            .thinking(
                BetaThinkingConfigAdaptive.builder()
                    .display(BetaThinkingConfigAdaptive.Display.SUMMARIZED)
                    .build()
            )
            .outputConfig(BetaOutputConfig.builder().effort(effort).build())
            // Automatic prompt caching of the growing conversation prefix.
            .cacheControl(BetaCacheControlEphemeral.builder().build())
        // Server-side refusal fallbacks: a declined request is re-run on Anthropic's recommended fallback model.
        // Not available for Haiku.
        if (!model.startsWith("claude-haiku")) {
            b.addBeta("server-side-fallback-2026-07-01")
            b.fallbacks(BetaFallbacksParam.ofDefault())
        }
        return b.build()
    }

    /** If a previous run was cancelled after a tool_use, answer the dangling tool calls so the history stays valid. */
    private fun repairHistory() {
        val last = history.lastOrNull() ?: return
        if (!last.isAssistant()) return
        val blocks = last.content().flatMap { it.contentBlockParams() }.orElse(emptyList())
        val ids = blocks.filter { it.isToolUse() }.map { it.asToolUse().id() }
        if (ids.isEmpty()) return
        history += BetaMessageParam.ofUserOfContentBlockParams(ids.map { id ->
            BetaContentBlockParam.ofToolResult(
                BetaToolResultBlockParam.builder().toolUseId(id).content("Vom Benutzer abgebrochen.").isError(true).build()
            )
        })
    }

    /**
     * After a mid-output fallback, thinking / tool_use blocks before the last fallback block must not be
     * echoed back (the fallback block itself stays in place).
     */
    private fun assistantParamFor(msg: BetaMessage): BetaMessageParam? {
        val param = msg.toParam()
        val blocks = param.content().flatMap { it.contentBlockParams() }.orElse(null) ?: return param
        val lastFallback = blocks.indexOfLast { it.isFallback() }
        val kept = if (lastFallback < 0) blocks else blocks.filterIndexed { i, b ->
            i >= lastFallback || !(b.isThinking() || b.isRedactedThinking() || b.isToolUse())
        }
        if (kept.isEmpty()) return null
        return if (lastFallback < 0) param else BetaMessageParam.ofAssistantOfContentBlockParams(kept)
    }

    private fun toolUsesToRun(msg: BetaMessage): List<BetaToolUseBlock> {
        val content = msg.content()
        val lastFallback = content.indexOfLast { it.isFallback() }
        return content.filterIndexed { i, _ -> i > lastFallback }.mapNotNull { it.toolUse().orElse(null) }
    }

    /** [spoken] = the request was asked by voice and the answer will be read aloud. */
    override suspend fun run(userText: String, ui: AgentUi, spoken: Boolean, images: List<ImageData>): Unit = withContext(Dispatchers.IO) {
        repairHistory()
        val text = if (spoken) "$userText\n\n$VOICE_NOTE" else userText
        history += if (images.isEmpty()) BetaMessageParam.ofUser(text) else userMessage(text, images)
        try {
            var turns = 0
            while (true) {
                coroutineContext.ensureActive()
                if (++turns > MAX_TURNS) {
                    ui.notice("Abgebrochen: mehr als $MAX_TURNS Schritte. Schreib 'weiter', um fortzufahren.")
                    break
                }
                val params = buildParams()
                val acc = BetaMessageAccumulator.create()
                ui.assistantTurnStarted()
                client().beta().messages().createStreaming(params).use { stream ->
                    currentStream = stream
                    val events = stream.stream().iterator()
                    while (events.hasNext()) {
                        coroutineContext.ensureActive()
                        val ev = events.next()
                        acc.accumulate(ev)
                        ev.contentBlockDelta().ifPresent { d ->
                            d.delta().text().ifPresent { ui.textDelta(it.text()) }
                            d.delta().thinking().ifPresent { ui.thinkingDelta(it.thinking()) }
                        }
                        ev.contentBlockStart().ifPresent { s ->
                            s.contentBlock().fallback().ifPresent {
                                ui.notice("Antwort wird von einem Fallback-Modell fortgesetzt.")
                            }
                        }
                    }
                }
                val msg = acc.message()
                val stop = msg.stopReason().orElse(null)

                if (stop == BetaStopReason.REFUSAL) {
                    // Never run tools from a refused turn; the partial output is discarded.
                    val why = msg.stopDetails().flatMap { it.explanation() }.orElse("")
                    ui.notice("Die Anfrage wurde vom Modell abgelehnt. $why".trim())
                    break
                }

                assistantParamFor(msg)?.let { history += it }
                val toolUses = toolUsesToRun(msg)

                if (stop == BetaStopReason.MAX_TOKENS && toolUses.isNotEmpty()) {
                    // A tool input cut off at max_tokens may parse as a valid but truncated object: don't run it.
                    history += BetaMessageParam.ofUserOfContentBlockParams(toolUses.map {
                        toolResult(it.id(), "Tool-Eingabe wurde bei max_tokens abgeschnitten und nicht ausgeführt. Arbeite in kleineren Schritten (z.B. Datei in Teilen schreiben).", true)
                    })
                    ui.notice("Antwort war zu lang – der Agent wird gebeten, in kleineren Schritten zu arbeiten.")
                    continue
                }
                if (stop == BetaStopReason.PAUSE_TURN) continue
                if (toolUses.isEmpty()) {
                    if (stop == BetaStopReason.MAX_TOKENS) ui.notice("Antwort wurde wegen Längenlimit abgeschnitten.")
                    break
                }

                val results = mutableListOf<BetaContentBlockParam>()
                for (tu in toolUses) {
                    coroutineContext.ensureActive()
                    results += runTool(tu, ui)
                }
                history += BetaMessageParam.ofUserOfContentBlockParams(results)
            }
        } finally {
            currentStream = null
            repairHistory()
        }
    }

    @Volatile
    private var currentStream: AutoCloseable? = null

    /** Closes an open response stream right away so a stop request doesn't wait for the next event. */
    override fun abortStream() {
        try {
            currentStream?.close()
        } catch (_: Exception) {
        }
    }

    private suspend fun runTool(tu: BetaToolUseBlock, ui: AgentUi): BetaContentBlockParam {
        val input = try {
            JSONObject(tu.input(Map::class.java) as Map<*, *>)
        } catch (e: Exception) {
            null
        }
        if (input == null) {
            val msg = "Ungültige Tool-Eingabe (kein gültiges JSON-Objekt): ${tu._input().toString().take(500)}"
            ui.toolStarted(tu.id(), tu.name(), "", null)
            ui.toolFinished(tu.id(), msg, true)
            return toolResult(tu.id(), msg, true)
        }
        val summary = tools.summarize(tu.name(), input)
        ui.toolStarted(tu.id(), tu.name(), summary, input)
        if (settings.askBeforeChanges && tools.needsApproval(tu.name(), input) && tu.name() !in sessionApproved) {
            val ok = ui.approve(tu.name(), summary, tools.approvalDetails(tu.name(), input))
            if (!ok) {
                val msg = "Der Benutzer hat diese Aktion abgelehnt."
                ui.toolFinished(tu.id(), msg, true)
                return toolResult(tu.id(), msg, true)
            }
        }
        val outcome = tools.execute(tu.name(), input)
        ui.toolFinished(tu.id(), outcome.text, outcome.isError)
        return toolResult(tu.id(), outcome.text, outcome.isError)
    }

    /** Images first, then the text (recommended order); the text may be empty when only images are sent. */
    private fun userMessage(text: String, images: List<ImageData>): BetaMessageParam =
        BetaMessageParam.ofUserOfContentBlockParams(
            images.map {
                BetaContentBlockParam.ofImage(
                    BetaBase64ImageSource.builder()
                        .mediaType(BetaBase64ImageSource.MediaType.of(it.mediaType))
                        .data(it.base64)
                        .build()
                )
            } + listOfNotNull(text.takeIf { it.isNotBlank() }?.let {
                BetaContentBlockParam.ofText(BetaTextBlockParam.builder().text(it).build())
            })
        )

    private fun toolResult(id: String, text: String, isError: Boolean): BetaContentBlockParam =
        BetaContentBlockParam.ofToolResult(
            BetaToolResultBlockParam.builder().toolUseId(id).content(text.ifEmpty { "(leer)" }).isError(isError).build()
        )

    companion object {
        const val MAX_TURNS = 60

        /** Appended to spoken requests: the answer is read aloud, so it must sound natural. */
        const val VOICE_NOTE = "(Per Sprache gestellt – deine Antwort wird vorgelesen. Erledige die Aufgabe vollständig mit den Tools, " +
            "antworte dann kurz und natürlich wie im Gespräch, meist ein bis drei Sätze, ohne Markdown, Listen, Tabellen oder Code, " +
            "Zahlen und Einheiten so, wie man sie ausspricht. Kurze Zwischenbemerkungen vor längeren Schritten sind in Ordnung.)"
    }
}

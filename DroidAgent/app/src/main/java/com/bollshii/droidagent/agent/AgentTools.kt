package com.bollshii.droidagent.agent

import android.app.ActivityManager
import android.app.AppOpsManager
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.AudioManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.BatteryManager
import android.os.Build
import android.os.Environment
import android.os.Process
import android.os.StatFs
import android.os.SystemClock
import android.os.VibrationEffect
import android.os.Vibrator
import android.provider.Settings
import android.webkit.MimeTypeMap
import com.anthropic.core.JsonValue
import com.anthropic.models.beta.messages.BetaTool
import com.bollshii.droidagent.AppSettings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.File
import java.io.FileInputStream
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Definition of one client-side tool the model can call. */
data class ToolDef(
    val name: String,
    val description: String,
    val props: Map<String, Map<String, Any>>,
    val required: List<String> = emptyList(),
) {
    fun toBeta(): BetaTool = BetaTool.builder()
        .name(name)
        .description(description)
        .inputSchema(
            BetaTool.InputSchema.builder()
                .type(JsonValue.from("object"))
                .properties(
                    BetaTool.InputSchema.Properties.builder().apply {
                        props.forEach { (k, v) -> putAdditionalProperty(k, JsonValue.from(v)) }
                    }.build()
                )
                .required(required)
                .build()
        )
        // Large inputs (file contents) stream as they are generated; inputs are validated in execute().
        .eagerInputStreaming(true)
        .build()
}

class ToolError(message: String) : Exception(message)

data class ToolOutcome(val text: String, val isError: Boolean = false)

/** All device-side tools: files, shell, logs, apps, intents, device controls, HTTP. */
class AgentTools(private val ctx: Context, private val settings: AppSettings) {

    // ---------- schema helpers ----------
    private fun s(d: String) = mapOf("type" to "string", "description" to d)
    private fun i(d: String) = mapOf("type" to "integer", "description" to d)
    private fun b(d: String) = mapOf("type" to "boolean", "description" to d)
    private fun e(d: String, values: List<String>) = mapOf("type" to "string", "enum" to values, "description" to d)
    private fun o(d: String) = mapOf("type" to "object", "description" to d, "additionalProperties" to mapOf("type" to "string"))

    val defs: List<ToolDef> = listOf(
        ToolDef(
            "list_directory",
            "Listet den Inhalt eines Ordners (Typ, Änderungsdatum, Größe, Name). Relative Pfade beziehen sich auf den Arbeitsordner; '~' ist der interne Speicher (/storage/emulated/0).",
            mapOf("path" to s("Ordnerpfad"), "show_hidden" to b("Versteckte Dateien (mit .) anzeigen, Standard true")),
            listOf("path"),
        ),
        ToolDef(
            "read_file",
            "Liest eine Textdatei mit Zeilennummern. Für große Dateien/Logs offset und limit verwenden. Binärdateien werden erkannt und nur beschrieben.",
            mapOf(
                "path" to s("Dateipfad"),
                "offset" to i("Erste Zeile (1-basiert), Standard 1"),
                "limit" to i("Maximale Zeilenanzahl, Standard 2000"),
            ),
            listOf("path"),
        ),
        ToolDef(
            "write_file",
            "Erstellt oder überschreibt eine Datei mit dem angegebenen Inhalt. Fehlende Ordner werden angelegt.",
            mapOf("path" to s("Dateipfad"), "content" to s("Vollständiger neuer Dateiinhalt")),
            listOf("path", "content"),
        ),
        ToolDef(
            "edit_file",
            "Ersetzt einen exakten Textabschnitt in einer Datei. old_string muss eindeutig sein, außer replace_all ist true.",
            mapOf(
                "path" to s("Dateipfad"),
                "old_string" to s("Exakt zu ersetzender Text"),
                "new_string" to s("Neuer Text"),
                "replace_all" to b("Alle Vorkommen ersetzen, Standard false"),
            ),
            listOf("path", "old_string", "new_string"),
        ),
        ToolDef(
            "create_directory",
            "Legt einen Ordner an (inklusive fehlender Elternordner).",
            mapOf("path" to s("Ordnerpfad")),
            listOf("path"),
        ),
        ToolDef(
            "delete_path",
            "Löscht eine Datei oder einen Ordner rekursiv.",
            mapOf("path" to s("Pfad")),
            listOf("path"),
        ),
        ToolDef(
            "move_path",
            "Verschiebt oder benennt eine Datei/einen Ordner um.",
            mapOf("source" to s("Quellpfad"), "destination" to s("Zielpfad")),
            listOf("source", "destination"),
        ),
        ToolDef(
            "copy_path",
            "Kopiert eine Datei oder einen Ordner rekursiv.",
            mapOf(
                "source" to s("Quellpfad"),
                "destination" to s("Zielpfad"),
                "overwrite" to b("Vorhandene Ziele überschreiben, Standard false"),
            ),
            listOf("source", "destination"),
        ),
        ToolDef(
            "search_files",
            "Durchsucht einen Ordner rekursiv nach Dateinamen (Glob wie *.log) und/oder Inhalt (Regex, ohne Groß-/Kleinschreibung).",
            mapOf(
                "path" to s("Startordner"),
                "name_glob" to s("Glob für Dateinamen, z.B. *.txt"),
                "content_regex" to s("Regex für Dateiinhalt"),
                "max_results" to i("Maximale Treffer, Standard 200"),
                "max_depth" to i("Maximale Ordnertiefe, Standard 12"),
            ),
            listOf("path"),
        ),
        ToolDef(
            "file_info",
            "Zeigt Details zu einer Datei/einem Ordner: Größe, Datum, Rechte, MIME-Typ, Anzahl Einträge.",
            mapOf("path" to s("Pfad")),
            listOf("path"),
        ),
        ToolDef(
            "run_shell",
            "Führt einen Shell-Befehl auf dem Handy aus (sh, als App-Benutzer; mit as_root=true über su, falls Root in den Einstellungen aktiviert ist). Liefert Exit-Code, stdout und stderr.",
            mapOf(
                "command" to s("Shell-Befehl"),
                "as_root" to b("Als root ausführen (su), Standard false"),
                "timeout_seconds" to i("Timeout in Sekunden, Standard 60, max 600"),
                "working_directory" to s("Arbeitsordner, Standard der Agent-Arbeitsordner"),
            ),
            listOf("command"),
        ),
        ToolDef(
            "termux_shell",
            "Führt einen Befehl in Termux aus (bash mit allen Termux-Paketen: python, git, curl, ssh, ffmpeg, adb …, Heimordner ${Termux.HOME}). " +
                "Pakete nachinstallieren mit 'pkg install -y <paket>'. Für Skripte und Werkzeuge, die die normale Android-Shell nicht hat.",
            mapOf(
                "command" to s("Bash-Befehl"),
                "timeout_seconds" to i("Timeout in Sekunden, Standard 120, max 1800"),
                "working_directory" to s("Arbeitsordner, Standard der Termux-Heimordner"),
            ),
            listOf("command"),
        ),
        ToolDef(
            "adb_shell",
            "Führt einen Befehl mit ADB-Shell-Rechten auf diesem Handy aus (über Termux und eine lokale ADB-Verbindung, ohne PC und ohne Root). " +
                "Damit geht mehr als mit run_shell: input tap/swipe/text/keyevent (Bildschirm bedienen), screencap -p <datei>, uiautomator dump (Bildschirminhalt als XML), " +
                "pm grant/revoke, pm disable-user, appops set, settings put system/secure/global, cmd, am start/force-stop, dumpsys, wm size/density.",
            mapOf(
                "command" to s("Befehl für die ADB-Shell, z.B. 'input tap 540 1200'"),
                "timeout_seconds" to i("Timeout in Sekunden, Standard 60, max 600"),
            ),
            listOf("command"),
        ),
        ToolDef(
            "read_logcat",
            "Liest das Android-Systemlog (logcat). Ohne READ_LOGS-Berechtigung/Root sind nur die Logs dieser App sichtbar.",
            mapOf(
                "lines" to i("Anzahl der letzten Zeilen, Standard 500, max 5000"),
                "priority" to e("Minimale Priorität", listOf("V", "D", "I", "W", "E", "F")),
                "filter" to s("Regex-Filter (ohne Groß-/Kleinschreibung) auf die Zeilen"),
                "package_name" to s("Nur Logs dieses laufenden Pakets"),
                "buffer" to e("Log-Puffer", listOf("main", "system", "crash", "events", "radio", "all")),
            ),
        ),
        ToolDef(
            "device_info",
            "Liefert Gerätedaten: Modell, Android-Version, Akku, RAM, Speicher, Netzwerk, Laufzeit, Root und welche Berechtigungen die App hat.",
            emptyMap(),
        ),
        ToolDef(
            "list_apps",
            "Listet installierte Apps (Name, Paket, Version, System-App ja/nein).",
            mapOf(
                "include_system" to b("System-Apps einschließen, Standard false"),
                "query" to s("Filter auf Name oder Paket"),
            ),
        ),
        ToolDef(
            "launch_app",
            "Startet eine installierte App anhand des Paketnamens.",
            mapOf("package_name" to s("Paketname, z.B. com.android.chrome")),
            listOf("package_name"),
        ),
        ToolDef(
            "open_intent",
            "Startet einen Android-Intent, z.B. eine Einstellungsseite (android.settings.WIFI_SETTINGS), eine URL (android.intent.action.VIEW + data) oder eine Datei.",
            mapOf(
                "action" to s("Intent-Action"),
                "data" to s("Daten-URI, z.B. https://… oder tel:… oder ein Dateipfad"),
                "mime_type" to s("MIME-Typ"),
                "package_name" to s("Ziel-Paket"),
                "extras" to o("String-Extras"),
            ),
            listOf("action"),
        ),
        ToolDef(
            "device_control",
            "Steuert Gerätefunktionen: Lautstärke lesen/setzen, Helligkeit (0-255), Taschenlampe, Vibration, Zwischenablage lesen/setzen.",
            mapOf(
                "action" to e(
                    "Aktion",
                    listOf("get_volume", "set_volume", "set_brightness", "flashlight_on", "flashlight_off", "vibrate", "get_clipboard", "set_clipboard"),
                ),
                "value" to s("Wert: Lautstärke-Stufe, Helligkeit 0-255, Vibrationsdauer in ms oder Text für die Zwischenablage"),
                "stream" to e("Audio-Stream für set_volume", listOf("music", "ring", "alarm", "notification", "call")),
            ),
            listOf("action"),
        ),
        ToolDef(
            "http_request",
            "Sendet eine HTTP-Anfrage vom Handy aus. Mit save_to wird die Antwort als Datei gespeichert (Downloads).",
            mapOf(
                "url" to s("URL"),
                "method" to e("HTTP-Methode", listOf("GET", "POST", "PUT", "DELETE", "HEAD", "PATCH")),
                "headers" to o("Header"),
                "body" to s("Request-Body"),
                "save_to" to s("Optionaler Dateipfad zum Speichern der Antwort"),
            ),
            listOf("url"),
        ),
    )

    // ---------- approval & display ----------

    fun needsApproval(name: String, input: JSONObject): Boolean = when (name) {
        "write_file", "edit_file", "delete_path", "move_path", "copy_path", "create_directory", "run_shell", "termux_shell", "adb_shell" -> true
        "http_request" -> input.has("save_to") || input.optString("method", "GET").uppercase() != "GET"
        "device_control" -> input.optString("action") !in setOf("get_volume", "get_clipboard")
        else -> false
    }

    fun summarize(name: String, input: JSONObject): String = when (name) {
        "run_shell" -> (if (input.optBoolean("as_root")) "# " else "$ ") + input.optString("command")
        "termux_shell" -> "termux$ " + input.optString("command")
        "adb_shell" -> "adb$ " + input.optString("command")
        "move_path", "copy_path" -> "${input.optString("source")} → ${input.optString("destination")}"
        "read_logcat" -> listOfNotNull(
            "logcat",
            input.optString("buffer").takeIf { it.isNotEmpty() },
            input.optString("package_name").takeIf { it.isNotEmpty() },
            input.optString("filter").takeIf { it.isNotEmpty() }?.let { "/$it/" },
        ).joinToString(" ")
        "launch_app", "list_apps" -> input.optString("package_name", input.optString("query"))
        "open_intent" -> input.optString("action") + " " + input.optString("data")
        "device_control" -> input.optString("action") + " " + input.optString("value")
        "http_request" -> input.optString("method", "GET") + " " + input.optString("url")
        "device_info" -> ""
        // Claude Code's own tools (when DroidAgent runs with the Claude plan)
        "Bash" -> "$ " + input.optString("command")
        "Read", "Write", "Edit", "MultiEdit" -> input.optString("file_path")
        "NotebookEdit" -> input.optString("notebook_path")
        "Glob", "Grep" -> input.optString("pattern") + input.optString("path").takeIf { it.isNotEmpty() }?.let { " in $it" }.orEmpty()
        "WebFetch" -> input.optString("url")
        "WebSearch" -> input.optString("query")
        "Task", "Agent" -> input.optString("description")
        else -> input.optString("path").ifEmpty { input.optString("file_path") }
    }

    /** Extra detail shown in the approval dialog. */
    fun approvalDetails(name: String, input: JSONObject): String = when (name) {
        "write_file", "Write" -> "Inhalt (${input.optString("content").length} Zeichen):\n" + input.optString("content").take(1500)
        "edit_file", "Edit" -> "Alt:\n${input.optString("old_string").take(700)}\n\nNeu:\n${input.optString("new_string").take(700)}"
        "http_request" -> input.optString("body").take(1000)
        "Bash" -> input.optString("description")
        else -> ""
    }

    /** Diff-style preview shown under a tool call in the chat ('+' added, '-' removed). */
    fun diffPreview(name: String, input: JSONObject): List<Pair<Char, String>> = when (name) {
        "edit_file", "Edit" -> input.optString("old_string").lines().take(12).map { '-' to it } +
            input.optString("new_string").lines().take(12).map { '+' to it }
        "write_file", "Write" -> input.optString("content").lines().let { lines ->
            lines.take(10).map { '+' to it } + if (lines.size > 10) listOf(' ' to "… +${lines.size - 10} Zeilen") else emptyList()
        }
        else -> emptyList()
    }

    // ---------- execution ----------

    suspend fun execute(name: String, input: JSONObject): ToolOutcome = withContext(Dispatchers.IO) {
        try {
            val text = when (name) {
                "list_directory" -> listDirectory(input)
                "read_file" -> readFile(input)
                "write_file" -> writeFile(input)
                "edit_file" -> editFile(input)
                "create_directory" -> createDirectory(input)
                "delete_path" -> deletePath(input)
                "move_path" -> movePath(input)
                "copy_path" -> copyPath(input)
                "search_files" -> searchFiles(input)
                "file_info" -> fileInfo(input)
                "run_shell" -> runShell(input)
                "termux_shell" -> {
                    val timeout = optInt(input, "timeout_seconds", 120).coerceIn(1, 1800).toLong()
                    Termux.format(Termux.shell(ctx, str(input, "command"), timeout, optStr(input, "working_directory")), timeout)
                }
                "adb_shell" -> {
                    val timeout = optInt(input, "timeout_seconds", 60).coerceIn(1, 600).toLong()
                    Termux.format(Termux.adbShell(ctx, str(input, "command"), timeout), timeout)
                }
                "read_logcat" -> readLogcat(input)
                "device_info" -> deviceInfo()
                "list_apps" -> listApps(input)
                "launch_app" -> launchApp(input)
                "open_intent" -> openIntent(input)
                "device_control" -> deviceControl(input)
                "http_request" -> httpRequest(input)
                else -> throw ToolError("Unbekanntes Tool: $name")
            }
            ToolOutcome(cap(text))
        } catch (e: ToolError) {
            ToolOutcome(e.message ?: "Fehler", isError = true)
        } catch (e: Exception) {
            ToolOutcome("${e.javaClass.simpleName}: ${e.message}", isError = true)
        }
    }

    // ---------- input helpers (also validate eagerly-streamed input) ----------

    private fun str(input: JSONObject, key: String): String {
        if (!input.has(key) || input.isNull(key)) throw ToolError("Parameter '$key' fehlt.")
        val v = input.get(key)
        if (v !is String) throw ToolError("Parameter '$key' muss ein String sein.")
        return v
    }

    private fun optStr(input: JSONObject, key: String): String? =
        if (input.has(key) && !input.isNull(key)) input.get(key).toString().takeIf { it.isNotEmpty() } else null

    private fun optInt(input: JSONObject, key: String, def: Int): Int =
        if (input.has(key) && !input.isNull(key)) input.optString(key).toIntOrNull()
            ?: throw ToolError("Parameter '$key' muss eine Zahl sein.") else def

    private fun optBool(input: JSONObject, key: String, def: Boolean): Boolean =
        if (input.has(key) && !input.isNull(key)) input.optBoolean(key, def) else def

    fun resolve(path: String): File {
        val t = path.trim()
        val expanded = when {
            t == "~" -> AppSettings.STORAGE_ROOT
            t.startsWith("~/") -> AppSettings.STORAGE_ROOT + t.substring(1)
            t == "/sdcard" || t.startsWith("/sdcard/") -> AppSettings.STORAGE_ROOT + t.removePrefix("/sdcard")
            else -> t
        }
        val f = File(expanded)
        val abs = if (f.isAbsolute) f else File(settings.workDir, expanded)
        return File(abs.toPath().normalize().toString())
    }

    private val root get() = settings.useRoot
    private fun q(s: String) = Shell.quote(s)

    private fun rootRun(cmd: String, stdin: ByteArray? = null): Shell.Result {
        val r = Shell.run(cmd, asRoot = true, timeoutSec = 120, stdin = stdin)
        if (r.exitCode != 0) throw ToolError("Root-Befehl fehlgeschlagen (Exit ${r.exitCode}): ${r.stderr.ifBlank { r.stdout }.take(2000)}")
        return r
    }

    private fun openInput(f: File): InputStream = when {
        f.canRead() -> FileInputStream(f)
        root -> Shell.rootCatStream(f.path)
        else -> throw ToolError("Keine Leseberechtigung für ${f.path}. Tipp: 'Alle Dateien'-Zugriff erteilen oder Root aktivieren.")
    }

    private fun exists(f: File): Boolean =
        f.exists() || (root && Shell.run("test -e ${q(f.path)}", asRoot = true, timeoutSec = 10).exitCode == 0)

    private fun isDir(f: File): Boolean =
        f.isDirectory || (root && Shell.run("test -d ${q(f.path)}", asRoot = true, timeoutSec = 10).exitCode == 0)

    private fun readAllText(f: File): String = openInput(f).use { it.readBytes().toString(Charsets.UTF_8) }

    private fun writeText(f: File, content: String) {
        try {
            f.parentFile?.mkdirs()
            f.writeText(content)
        } catch (e: Exception) {
            if (!root) throw ToolError("Schreiben fehlgeschlagen: ${e.message}. Tipp: 'Alle Dateien'-Zugriff erteilen oder Root aktivieren.")
            rootRun("mkdir -p ${q(f.parent ?: "/")} && cat > ${q(f.path)}", stdin = content.toByteArray())
        }
    }

    // ---------- file tools ----------

    private val dateFmt = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.GERMANY)

    private fun listDirectory(input: JSONObject): String {
        val dir = resolve(str(input, "path"))
        val showHidden = optBool(input, "show_hidden", true)
        val files = dir.listFiles()
        if (files == null) {
            if (root) return "Ordner ${dir.path} (über root):\n" + rootRun("ls -la ${q(dir.path)}").stdout
            throw ToolError(
                if (!dir.exists()) "Ordner existiert nicht: ${dir.path}"
                else "Kein Zugriff auf ${dir.path}. Tipp: 'Alle Dateien'-Zugriff erteilen oder Root aktivieren."
            )
        }
        val sorted = files.filter { showHidden || !it.name.startsWith(".") }
            .sortedWith(compareBy<File>({ !it.isDirectory }, { it.name.lowercase() }))
        val sb = StringBuilder("Ordner ${dir.path} — ${sorted.size} Einträge\n")
        for (f in sorted.take(1500)) {
            val type = if (f.isDirectory) "d" else "-"
            val size = if (f.isDirectory) "-" else human(f.length())
            sb.append("$type  ${dateFmt.format(Date(f.lastModified()))}  ${size.padStart(9)}  ${f.name}${if (f.isDirectory) "/" else ""}\n")
        }
        if (sorted.size > 1500) sb.append("… ${sorted.size - 1500} weitere Einträge nicht angezeigt\n")
        return sb.toString()
    }

    private fun readFile(input: JSONObject): String {
        val f = resolve(str(input, "path"))
        val offset = optInt(input, "offset", 1).coerceAtLeast(1)
        val limit = optInt(input, "limit", 2000).coerceIn(1, 20000)
        if (!exists(f)) throw ToolError("Datei existiert nicht: ${f.path}")
        if (isDir(f)) throw ToolError("${f.path} ist ein Ordner – benutze list_directory.")
        BufferedInputStream(openInput(f)).use { bis ->
            bis.mark(16384)
            val head = ByteArray(8000)
            val n = bis.read(head).coerceAtLeast(0)
            bis.reset()
            if ((0 until n).any { head[it] == 0.toByte() }) {
                return "Binärdatei: ${f.path} (${human(f.length())}, Typ ${mimeOf(f) ?: "unbekannt"}). " +
                    "Für Inhalte z.B. run_shell mit 'strings', 'xxd' oder 'hexdump' verwenden."
            }
            val sb = StringBuilder()
            var lineNo = 0
            var shown = 0
            bis.bufferedReader().lineSequence().forEach { line ->
                lineNo++
                if (lineNo >= offset && shown < limit && sb.length < 120_000) {
                    val l = if (line.length > 2000) line.take(2000) + " …[Zeile gekürzt]" else line
                    sb.append(String.format(Locale.ROOT, "%6d\t%s\n", lineNo, l))
                    shown++
                }
            }
            val header = "Datei ${f.path} — $lineNo Zeilen, ${human(f.length())}; Zeilen $offset–${offset + shown - 1}\n"
            val footer = if (offset + shown - 1 < lineNo) "\n… weitere Zeilen vorhanden: offset=${offset + shown} verwenden." else ""
            return header + sb + footer
        }
    }

    private fun writeFile(input: JSONObject): String {
        val f = resolve(str(input, "path"))
        val content = str(input, "content")
        val existed = exists(f)
        if (existed && isDir(f)) throw ToolError("${f.path} ist ein Ordner.")
        writeText(f, content)
        return "${if (existed) "Überschrieben" else "Neu erstellt"}: ${f.path} (${content.toByteArray().size} Bytes, ${content.lines().size} Zeilen)"
    }

    private fun editFile(input: JSONObject): String {
        val f = resolve(str(input, "path"))
        val old = str(input, "old_string")
        val new = str(input, "new_string")
        val all = optBool(input, "replace_all", false)
        if (old.isEmpty()) throw ToolError("old_string darf nicht leer sein.")
        if (!exists(f)) throw ToolError("Datei existiert nicht: ${f.path}")
        val text = readAllText(f)
        var count = 0
        var idx = text.indexOf(old)
        while (idx >= 0) {
            count++
            idx = text.indexOf(old, idx + old.length)
        }
        if (count == 0) throw ToolError("old_string wurde in ${f.path} nicht gefunden (auf exakte Leerzeichen/Einrückung achten).")
        if (count > 1 && !all) throw ToolError("old_string kommt $count-mal vor. Mehr Kontext angeben oder replace_all=true setzen.")
        val updated = if (all) text.replace(old, new) else text.replaceFirst(old, new)
        writeText(f, updated)
        return "Bearbeitet: ${f.path} ($count Ersetzung${if (count > 1) "en" else ""})"
    }

    private fun createDirectory(input: JSONObject): String {
        val d = resolve(str(input, "path"))
        if (d.isDirectory) return "Ordner existiert bereits: ${d.path}"
        if (!d.mkdirs()) {
            if (!root) throw ToolError("Ordner konnte nicht erstellt werden: ${d.path}")
            rootRun("mkdir -p ${q(d.path)}")
        }
        return "Ordner erstellt: ${d.path}"
    }

    private val protectedPaths = setOf("/", "/system", "/data", "/vendor", "/storage", "/storage/emulated", AppSettings.STORAGE_ROOT, "/sdcard")

    private fun deletePath(input: JSONObject): String {
        val f = resolve(str(input, "path"))
        if (f.path in protectedPaths) throw ToolError("Löschen von ${f.path} ist aus Sicherheitsgründen gesperrt.")
        if (!exists(f)) throw ToolError("Pfad existiert nicht: ${f.path}")
        val ok = if (f.isDirectory) f.deleteRecursively() else f.delete()
        if (!ok || f.exists()) {
            if (!root) throw ToolError("Löschen fehlgeschlagen: ${f.path}")
            rootRun("rm -rf ${q(f.path)}")
        }
        return "Gelöscht: ${f.path}"
    }

    private fun movePath(input: JSONObject): String {
        val src = resolve(str(input, "source"))
        var dst = resolve(str(input, "destination"))
        if (!exists(src)) throw ToolError("Quelle existiert nicht: ${src.path}")
        if (dst.isDirectory) dst = File(dst, src.name)
        if (dst.exists()) throw ToolError("Ziel existiert bereits: ${dst.path}")
        dst.parentFile?.mkdirs()
        if (!src.renameTo(dst)) {
            val copied = try {
                src.copyRecursively(dst, overwrite = false)
            } catch (_: Exception) {
                false
            }
            if (copied) {
                src.deleteRecursively()
            } else {
                if (!root) throw ToolError("Verschieben fehlgeschlagen: ${src.path} → ${dst.path}")
                rootRun("mv ${q(src.path)} ${q(dst.path)}")
            }
        }
        return "Verschoben: ${src.path} → ${dst.path}"
    }

    private fun copyPath(input: JSONObject): String {
        val src = resolve(str(input, "source"))
        var dst = resolve(str(input, "destination"))
        val overwrite = optBool(input, "overwrite", false)
        if (!exists(src)) throw ToolError("Quelle existiert nicht: ${src.path}")
        if (dst.isDirectory) dst = File(dst, src.name)
        try {
            src.copyRecursively(dst, overwrite)
        } catch (e: FileAlreadyExistsException) {
            throw ToolError("Ziel existiert bereits: ${e.file.path} (overwrite=true zum Überschreiben)")
        } catch (e: Exception) {
            if (!root) throw ToolError("Kopieren fehlgeschlagen: ${e.message}")
            rootRun("cp -r${if (overwrite) "f" else "n"} ${q(src.path)} ${q(dst.path)}")
        }
        return "Kopiert: ${src.path} → ${dst.path}"
    }

    private fun globToRegex(glob: String): Regex {
        val sb = StringBuilder()
        for (c in glob) when (c) {
            '*' -> sb.append(".*")
            '?' -> sb.append('.')
            '.', '(', ')', '+', '|', '^', '$', '@', '%', '{', '}', '[', ']', '\\' -> sb.append('\\').append(c)
            else -> sb.append(c)
        }
        return Regex(sb.toString(), RegexOption.IGNORE_CASE)
    }

    private fun searchFiles(input: JSONObject): String {
        val start = resolve(str(input, "path"))
        val nameRx = optStr(input, "name_glob")?.let { globToRegex(it) }
        val contentRx = optStr(input, "content_regex")?.let {
            try {
                Regex(it, RegexOption.IGNORE_CASE)
            } catch (e: Exception) {
                throw ToolError("Ungültige Regex: ${e.message}")
            }
        }
        val max = optInt(input, "max_results", 200).coerceIn(1, 2000)
        val depth = optInt(input, "max_depth", 12).coerceIn(1, 50)
        if (!start.isDirectory) throw ToolError("Kein Ordner oder kein Zugriff: ${start.path}")
        val results = mutableListOf<String>()
        var scanned = 0
        val walk = start.walkTopDown().maxDepth(depth)
            .onEnter { d -> !d.path.startsWith("/proc") && !d.path.startsWith("/sys") && d.canRead() }
        for (f in walk) {
            if (results.size >= max || scanned > 300_000) break
            if (!f.isFile) continue
            scanned++
            if (nameRx != null && !nameRx.matches(f.name)) continue
            if (contentRx == null) {
                results += "${f.path}  (${human(f.length())})"
                continue
            }
            if (f.length() > 5_000_000 || !f.canRead() || looksBinary(f)) continue
            try {
                f.useLines { lines ->
                    lines.forEachIndexed { idx, line ->
                        if (results.size < max && contentRx.containsMatchIn(line)) {
                            results += "${f.path}:${idx + 1}: ${line.trim().take(300)}"
                        }
                    }
                }
            } catch (_: Exception) {
            }
        }
        val more = if (results.size >= max) "\n(Trefferlimit $max erreicht)" else ""
        return if (results.isEmpty()) "Keine Treffer in ${start.path} ($scanned Dateien geprüft)."
        else "${results.size} Treffer ($scanned Dateien geprüft):\n" + results.joinToString("\n") + more
    }

    private fun looksBinary(f: File): Boolean = try {
        FileInputStream(f).use { s ->
            val buf = ByteArray(1024)
            val n = s.read(buf)
            (0 until n.coerceAtLeast(0)).any { buf[it] == 0.toByte() }
        }
    } catch (_: Exception) {
        true
    }

    private fun fileInfo(input: JSONObject): String {
        val f = resolve(str(input, "path"))
        if (!f.exists()) {
            if (root) return rootRun("ls -ld ${q(f.path)}; stat ${q(f.path)} 2>/dev/null").stdout
            throw ToolError("Pfad existiert nicht oder kein Zugriff: ${f.path}")
        }
        val sb = StringBuilder()
        sb.append("Pfad: ${f.path}\n")
        sb.append("Typ: ${if (f.isDirectory) "Ordner" else "Datei"}\n")
        if (f.isDirectory) sb.append("Einträge: ${f.list()?.size ?: "kein Zugriff"}\n")
        else sb.append("Größe: ${human(f.length())} (${f.length()} Bytes)\nMIME: ${mimeOf(f) ?: "unbekannt"}\n")
        sb.append("Geändert: ${dateFmt.format(Date(f.lastModified()))}\n")
        sb.append("Rechte (App): lesen=${f.canRead()} schreiben=${f.canWrite()} ausführen=${f.canExecute()}\n")
        val ls = Shell.run("ls -ld ${q(f.path)}", timeoutSec = 10).stdout.trim()
        if (ls.isNotEmpty()) sb.append("ls: $ls\n")
        return sb.toString()
    }

    // ---------- shell & logs ----------

    private fun runShell(input: JSONObject): String {
        val cmd = str(input, "command")
        val asRoot = optBool(input, "as_root", false)
        if (asRoot && !root) throw ToolError("Root ist in den Einstellungen deaktiviert. Ohne as_root erneut versuchen oder den Benutzer bitten, Root zu aktivieren.")
        val timeout = optInt(input, "timeout_seconds", 60).coerceIn(1, 600).toLong()
        val cwd = optStr(input, "working_directory")?.let { resolve(it) } ?: File(settings.workDir)
        val r = Shell.run(cmd, asRoot = asRoot, timeoutSec = timeout, cwd = cwd)
        return buildString {
            append("Exit-Code: ${r.exitCode}${if (r.timedOut) " (Timeout nach ${timeout}s, Prozess beendet)" else ""}\n")
            if (r.stdout.isNotEmpty()) append("--- stdout ---\n").append(r.stdout).append('\n')
            if (r.stderr.isNotEmpty()) append("--- stderr ---\n").append(r.stderr).append('\n')
            if (r.stdout.isEmpty() && r.stderr.isEmpty()) append("(keine Ausgabe)\n")
        }
    }

    private fun hasPerm(p: String) = ctx.checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED

    private fun readLogcat(input: JSONObject): String {
        val lines = optInt(input, "lines", 500).coerceIn(1, 5000)
        val prio = optStr(input, "priority")?.uppercase()?.takeIf { it in listOf("V", "D", "I", "W", "E", "F") } ?: "V"
        val buffer = optStr(input, "buffer")
        val filter = optStr(input, "filter")?.let {
            try {
                Regex(it, RegexOption.IGNORE_CASE)
            } catch (e: Exception) {
                throw ToolError("Ungültige Regex: ${e.message}")
            }
        }
        val pkg = optStr(input, "package_name")
        val notes = mutableListOf<String>()
        val cmd = StringBuilder("logcat -d -v threadtime")
        // Read more lines than requested when filtering so the filter has something to work with.
        cmd.append(" -t ${if (filter != null) (lines * 10).coerceAtMost(50000) else lines}")
        if (buffer != null) cmd.append(" -b $buffer")
        if (pkg != null) {
            val pid = Shell.run("pidof ${q(pkg)}", asRoot = root, timeoutSec = 10).stdout.trim().split(" ").firstOrNull { it.isNotBlank() }
            if (pid != null) cmd.append(" --pid=$pid") else notes += "Paket $pkg läuft gerade nicht – zeige ungefilterte Logs."
        }
        cmd.append(" *:$prio")
        val r = Shell.run(cmd.toString(), asRoot = root, timeoutSec = 60)
        var out = r.stdout.lines()
        if (filter != null) out = out.filter { filter.containsMatchIn(it) }
        out = out.takeLast(lines)
        if (!root && !hasPerm("android.permission.READ_LOGS")) {
            notes += "Ohne READ_LOGS-Berechtigung oder Root sind nur die Logs dieser App sichtbar. " +
                "Freischalten per PC: adb shell pm grant ${ctx.packageName} android.permission.READ_LOGS"
        }
        return buildString {
            notes.forEach { append("Hinweis: $it\n") }
            if (r.stderr.isNotBlank()) append("stderr: ${r.stderr.take(1000)}\n")
            append("${out.size} Zeilen:\n")
            append(out.joinToString("\n"))
        }
    }

    // ---------- device ----------

    private fun deviceInfo(): String {
        val sb = StringBuilder()
        sb.append("Gerät: ${Build.MANUFACTURER} ${Build.MODEL} (${Build.DEVICE})\n")
        sb.append("Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT}), Sicherheitspatch ${Build.VERSION.SECURITY_PATCH}\n")
        sb.append("Build: ${Build.DISPLAY}, ABI: ${Build.SUPPORTED_ABIS.joinToString()}\n")
        val battery = ctx.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        if (battery != null) {
            val level = battery.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
            val scale = battery.getIntExtra(BatteryManager.EXTRA_SCALE, 100)
            val status = battery.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
            val temp = battery.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0) / 10.0
            val charging = status == BatteryManager.BATTERY_STATUS_CHARGING || status == BatteryManager.BATTERY_STATUS_FULL
            sb.append("Akku: ${level * 100 / scale}% ${if (charging) "(lädt)" else ""}, ${temp}°C\n")
        }
        val am = ctx.getSystemService(ActivityManager::class.java)
        val mi = ActivityManager.MemoryInfo().also { am.getMemoryInfo(it) }
        sb.append("RAM: ${human(mi.availMem)} frei von ${human(mi.totalMem)}${if (mi.lowMemory) " (wenig Speicher!)" else ""}\n")
        val st = StatFs(Environment.getExternalStorageDirectory().path)
        sb.append("Speicher: ${human(st.availableBytes)} frei von ${human(st.totalBytes)}\n")
        val cm = ctx.getSystemService(ConnectivityManager::class.java)
        val caps = cm.getNetworkCapabilities(cm.activeNetwork)
        val net = when {
            caps == null -> "keine Verbindung"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "WLAN"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "Mobilfunk"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "Ethernet"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN) -> "VPN"
            else -> "andere"
        }
        sb.append("Netzwerk: $net\n")
        sb.append("Laufzeit seit Start: ${SystemClock.elapsedRealtime() / 3_600_000}h ${(SystemClock.elapsedRealtime() / 60_000) % 60}min\n")
        sb.append("Root aktiviert (Einstellung): ${settings.useRoot}\n")
        sb.append("Berechtigungen:\n")
        permissionStatus().forEach { (k, v) -> sb.append("  - $k: ${if (v) "ja" else "nein"}\n") }
        return sb.toString()
    }

    fun permissionStatus(): List<Pair<String, Boolean>> {
        val allFiles = if (Build.VERSION.SDK_INT >= 30) Environment.isExternalStorageManager()
        else hasPerm(android.Manifest.permission.WRITE_EXTERNAL_STORAGE)
        val appOps = ctx.getSystemService(AppOpsManager::class.java)
        @Suppress("DEPRECATION")
        val usage = appOps.checkOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), ctx.packageName) == AppOpsManager.MODE_ALLOWED
        return listOf(
            "Alle Dateien (MANAGE_EXTERNAL_STORAGE)" to allFiles,
            "Systemeinstellungen ändern (WRITE_SETTINGS)" to Settings.System.canWrite(ctx),
            "Nutzungsdaten (PACKAGE_USAGE_STATS)" to usage,
            "System-Logs (READ_LOGS, per ADB)" to hasPerm("android.permission.READ_LOGS"),
            "Sichere Einstellungen (WRITE_SECURE_SETTINGS, per ADB)" to hasPerm("android.permission.WRITE_SECURE_SETTINGS"),
            "dumpsys (DUMP, per ADB)" to hasPerm("android.permission.DUMP"),
        )
    }

    private fun listApps(input: JSONObject): String {
        val includeSystem = optBool(input, "include_system", false)
        val query = optStr(input, "query")?.lowercase()
        val pm = ctx.packageManager
        @Suppress("DEPRECATION")
        val apps = pm.getInstalledApplications(0)
        val rows = apps.asSequence()
            .filter { includeSystem || (it.flags and ApplicationInfo.FLAG_SYSTEM) == 0 }
            .map { ai ->
                val label = pm.getApplicationLabel(ai).toString()
                val ver = try {
                    @Suppress("DEPRECATION")
                    pm.getPackageInfo(ai.packageName, 0).versionName
                } catch (_: Exception) {
                    null
                }
                Triple(label, ai, ver)
            }
            .filter { (label, ai, _) -> query == null || label.lowercase().contains(query) || ai.packageName.lowercase().contains(query) }
            .sortedBy { it.first.lowercase() }
            .toList()
        return "${rows.size} Apps:\n" + rows.take(800).joinToString("\n") { (label, ai, ver) ->
            "$label | ${ai.packageName} | ${ver ?: "?"}${if ((ai.flags and ApplicationInfo.FLAG_SYSTEM) != 0) " | System" else ""}${if (!ai.enabled) " | deaktiviert" else ""}"
        }
    }

    private suspend fun launchApp(input: JSONObject): String {
        val pkg = str(input, "package_name")
        val intent = ctx.packageManager.getLaunchIntentForPackage(pkg)
            ?: throw ToolError("Keine startbare App mit Paket $pkg gefunden.")
        withContext(Dispatchers.Main) { ctx.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
        return "App gestartet: $pkg"
    }

    fun uriFor(pathOrUri: String): Uri =
        if (Regex("^[a-zA-Z][a-zA-Z0-9+.-]*:").containsMatchIn(pathOrUri) && !pathOrUri.startsWith("/")) Uri.parse(pathOrUri)
        else androidx.core.content.FileProvider.getUriForFile(ctx, ctx.packageName + ".files", resolve(pathOrUri))

    private suspend fun openIntent(input: JSONObject): String {
        val intent = Intent(str(input, "action"))
        val data = optStr(input, "data")
        val mime = optStr(input, "mime_type")
        val uri = data?.let { uriFor(it) }
        when {
            uri != null && mime != null -> intent.setDataAndType(uri, mime)
            uri != null -> {
                if (uri.scheme == "content") intent.setDataAndType(uri, mimeOf(File(data)) ?: "*/*") else intent.data = uri
            }
            mime != null -> intent.type = mime
        }
        if (uri?.scheme == "content") intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        optStr(input, "package_name")?.let { intent.setPackage(it) }
        input.optJSONObject("extras")?.let { ex -> ex.keys().forEach { k -> intent.putExtra(k, ex.optString(k)) } }
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        try {
            withContext(Dispatchers.Main) { ctx.startActivity(intent) }
        } catch (e: ActivityNotFoundException) {
            throw ToolError("Keine App kann diesen Intent verarbeiten: ${e.message}")
        } catch (e: SecurityException) {
            throw ToolError("Nicht erlaubt: ${e.message}")
        }
        return "Intent gestartet: ${intent.action} ${uri ?: ""}"
    }

    private suspend fun deviceControl(input: JSONObject): String {
        val action = str(input, "action")
        val value = optStr(input, "value")
        val audio = ctx.getSystemService(AudioManager::class.java)
        val streams = mapOf(
            "music" to AudioManager.STREAM_MUSIC, "ring" to AudioManager.STREAM_RING,
            "alarm" to AudioManager.STREAM_ALARM, "notification" to AudioManager.STREAM_NOTIFICATION,
            "call" to AudioManager.STREAM_VOICE_CALL,
        )
        return when (action) {
            "get_volume" -> streams.entries.joinToString("\n") { (n, s) -> "$n: ${audio.getStreamVolume(s)}/${audio.getStreamMaxVolume(s)}" }
            "set_volume" -> {
                val s = streams[optStr(input, "stream") ?: "music"] ?: throw ToolError("Unbekannter Stream")
                val v = value?.toIntOrNull() ?: throw ToolError("value muss die Lautstärke-Stufe sein")
                val clamped = v.coerceIn(0, audio.getStreamMaxVolume(s))
                try {
                    audio.setStreamVolume(s, clamped, AudioManager.FLAG_SHOW_UI)
                } catch (e: SecurityException) {
                    throw ToolError("Nicht erlaubt (evtl. 'Nicht stören' aktiv): ${e.message}")
                }
                "Lautstärke gesetzt: $clamped/${audio.getStreamMaxVolume(s)}"
            }
            "set_brightness" -> {
                if (!Settings.System.canWrite(ctx)) throw ToolError(
                    "Berechtigung 'Systemeinstellungen ändern' fehlt. Mit open_intent action=android.settings.action.MANAGE_WRITE_SETTINGS data=package:${ctx.packageName} öffnen lassen."
                )
                val v = value?.toIntOrNull()?.coerceIn(0, 255) ?: throw ToolError("value muss 0-255 sein")
                Settings.System.putInt(ctx.contentResolver, Settings.System.SCREEN_BRIGHTNESS_MODE, Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL)
                Settings.System.putInt(ctx.contentResolver, Settings.System.SCREEN_BRIGHTNESS, v)
                "Helligkeit gesetzt: $v/255"
            }
            "flashlight_on", "flashlight_off" -> {
                val cam = ctx.getSystemService(CameraManager::class.java)
                val id = cam.cameraIdList.firstOrNull {
                    cam.getCameraCharacteristics(it).get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
                } ?: throw ToolError("Keine Taschenlampe gefunden")
                cam.setTorchMode(id, action == "flashlight_on")
                "Taschenlampe ${if (action == "flashlight_on") "an" else "aus"}"
            }
            "vibrate" -> {
                val ms = value?.toLongOrNull()?.coerceIn(1, 5000) ?: 300L
                ctx.getSystemService(Vibrator::class.java).vibrate(VibrationEffect.createOneShot(ms, VibrationEffect.DEFAULT_AMPLITUDE))
                "Vibriert: ${ms}ms"
            }
            "get_clipboard" -> withContext(Dispatchers.Main) {
                val cb = ctx.getSystemService(ClipboardManager::class.java)
                val clip = cb.primaryClip
                if (clip == null || clip.itemCount == 0) "Zwischenablage leer (oder App nicht im Vordergrund)."
                else "Zwischenablage:\n" + clip.getItemAt(0).coerceToText(ctx)
            }
            "set_clipboard" -> withContext(Dispatchers.Main) {
                val cb = ctx.getSystemService(ClipboardManager::class.java)
                cb.setPrimaryClip(ClipData.newPlainText("DroidAgent", value ?: ""))
                "In Zwischenablage kopiert (${(value ?: "").length} Zeichen)."
            }
            else -> throw ToolError("Unbekannte Aktion: $action")
        }
    }

    private fun httpRequest(input: JSONObject): String {
        val url = URL(str(input, "url"))
        val method = optStr(input, "method")?.uppercase() ?: "GET"
        val conn = url.openConnection() as HttpURLConnection
        conn.requestMethod = if (method == "PATCH") "POST" else method
        if (method == "PATCH") conn.setRequestProperty("X-HTTP-Method-Override", "PATCH")
        conn.connectTimeout = 20_000
        conn.readTimeout = 60_000
        conn.setRequestProperty("User-Agent", "DroidAgent/1.0")
        input.optJSONObject("headers")?.let { h -> h.keys().forEach { k -> conn.setRequestProperty(k, h.optString(k)) } }
        optStr(input, "body")?.let { body ->
            conn.doOutput = true
            conn.outputStream.use { it.write(body.toByteArray()) }
        }
        val code = conn.responseCode
        val type = conn.contentType ?: ""
        val stream = (if (code >= 400) conn.errorStream else conn.inputStream)
        val saveTo = optStr(input, "save_to")
        val header = "HTTP $code ${conn.responseMessage ?: ""}\nContent-Type: $type\nContent-Length: ${conn.contentLengthLong}\n"
        if (stream == null) return header
        stream.use { s ->
            if (saveTo != null) {
                val f = resolve(saveTo)
                f.parentFile?.mkdirs()
                val bytes = f.outputStream().use { s.copyTo(it) }
                return header + "Gespeichert: ${f.path} (${human(bytes)})"
            }
            val isText = type.isEmpty() || type.startsWith("text") || type.contains("json") || type.contains("xml") || type.contains("javascript")
            if (!isText) return header + "Binäre Antwort nicht angezeigt – save_to verwenden, um sie zu speichern."
            return header + "\n" + s.readBytes().toString(Charsets.UTF_8)
        }
    }

    // ---------- misc ----------

    private fun mimeOf(f: File): String? =
        MimeTypeMap.getSingleton().getMimeTypeFromExtension(f.extension.lowercase())

    companion object {
        const val MAX_RESULT_CHARS = 40_000

        fun human(bytes: Long): String {
            if (bytes < 1024) return "$bytes B"
            val units = listOf("KB", "MB", "GB", "TB")
            var v = bytes.toDouble() / 1024
            var u = 0
            while (v >= 1024 && u < units.size - 1) {
                v /= 1024; u++
            }
            return String.format(Locale.GERMANY, "%.1f %s", v, units[u])
        }

        /** Keeps head and tail of very long tool output so the context stays manageable. */
        fun cap(s: String, max: Int = MAX_RESULT_CHARS): String =
            if (s.length <= max) s
            else s.take(max * 3 / 4) + "\n\n… [${s.length - max} Zeichen gekürzt] …\n\n" + s.takeLast(max / 4)
    }
}

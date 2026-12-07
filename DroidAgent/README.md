# DroidAgent

Ein KI-Agent für Android, der wie Claude Code auf dem PC direkt auf dem Handy arbeitet: Du schreibst im Chat eine Aufgabe, und Claude erledigt sie selbst mit Tools. Es kann Dateien ansehen, erstellen und bearbeiten, Shell-Befehle ausführen, Logs analysieren, Apps starten und Gerätefunktionen steuern. Dazu gibt es einen Dateimanager im Stil des Windows Explorers mit eingebautem Texteditor.

## Funktionen

**Agent (Chat)**
- Läuft mit deinem **Claude-Abo** (Pro/Max) über das offizielle Claude Code in Termux, ohne API-Key und ohne Guthaben, oder wahlweise mit einem API-Key
- Claude (Standard: Opus 5.5) mit Streaming, sichtbaren Tool-Aufrufen und kurzen Zusammenfassungen seiner Überlegungen
- **Bilder anhängen** (📎): aus der Galerie, mit der Kamera oder aus einer anderen App über „Teilen → An DroidAgent“. Bis zu 10 Bilder pro Nachricht, auf höchstens 1568 Pixel verkleinert; geht mit Abo und API-Key
- **Remote Control**: den Agenten auf dem Handy von claude.ai/code oder der Claude-App aus steuern, z.B. am PC (siehe unten)
- Tools: `list_directory`, `read_file`, `write_file`, `edit_file`, `create_directory`, `delete_path`, `move_path`, `copy_path`, `search_files`, `file_info`, `run_shell`, `read_logcat`, `device_info`, `list_apps`, `launch_app`, `open_intent`, `device_control` (Lautstärke, Helligkeit, Taschenlampe, Vibration, Zwischenablage), `http_request`
- Bestätigung vor verändernden Aktionen (abschaltbar), „Immer erlauben“ pro Tool und Sitzung
- Root-Modus: `su` für Shell-Befehle; Datei-Tools greifen bei fehlenden Rechten automatisch auf Root zurück
- **Mehrere Chats** (☰ oben links): Jeder Chat wird gespeichert, auch über einen Neustart der App hinweg. In der Liste wechselst du zu einem älteren Chat und machst dort weiter; umbenennen und löschen geht über ⋮. Mit dem Claude-Abo setzt Claude Code die Sitzung des Chats fort (`--resume`). Kennt die Engine den Chat nicht mehr, etwa nach einem Neustart mit API-Key oder nach dem Wechsel der Anbindung, wird der bisherige Verlauf als Text mitgeschickt
- Stopp-Knopf und Neuer Chat (+); bei Ablehnung durch die Sicherheitsfilter springt automatisch ein Fallback-Modell ein

**Dateien**
- Ordner durchsuchen, versteckte Dateien, Home und `/`
- Neue Datei oder neuer Ordner, Umbenennen, Kopieren, Ausschneiden, Einfügen, Löschen, Eigenschaften
- Textdateien im Editor bearbeiten, andere Dateien mit passenden Apps öffnen oder teilen
- „Agent fragen“ für eine Datei oder einen Ordner, aktuellen Ordner als Arbeitsordner des Agenten setzen

## Einrichtung

1. APK installieren (siehe unten) und die App öffnen.
2. Claude anbinden (Einstellungen → **Claude-Anbindung**):
   - **Claude-Abo** (Standard): nutzt dein Pro- oder Max-Abo wie Claude Code am PC. Voraussetzung ist Termux mit Zugriff für DroidAgent (DroidSetup Schritt 4 richtet das ein). **„Claude Code installieren“** öffnet Termux und installiert Ubuntu (proot-distro, etwa 1 GB) und Claude Code mit dem offiziellen Installer von Anthropic. Das dauert beim ersten Mal 5–15 Minuten. Am Ende meldest du dich an: Link lange drücken → „Open URL“, im Browser mit dem Claude-Konto anmelden und einen angezeigten Code in Termux einfügen. Danach **„Prüfen“** antippen. Die Nutzung zählt zu den Limits deines Abos.
   - **API-Key (Guthaben)**: „Mit Claude-Konto anmelden“ öffnet die Claude-Plattform (platform.claude.com). Dort **Create Key** wählen und den Key kopieren. Zurück in der App wird er aus der Zwischenablage übernommen, geprüft und die Zwischenablage geleert. Die Nutzung wird über die Plattform nach Verbrauch abgerechnet.
3. **Zugriff auf alle Dateien erteilen** antippen und für DroidAgent erlauben.
4. Optional, für mehr Zugriff ohne Root: am einfachsten mit dem Windows-Programm [DroidSetup](../DroidSetup/) („DroidAgent-Rechte erteilen“). Von Hand: USB-Debugging einschalten, das Handy an den PC anschließen und ausführen:
   ```
   adb shell pm grant com.bollshii.droidagent android.permission.READ_LOGS
   adb shell pm grant com.bollshii.droidagent android.permission.WRITE_SECURE_SETTINGS
   adb shell pm grant com.bollshii.droidagent android.permission.DUMP
   adb shell appops set com.bollshii.droidagent GET_USAGE_STATS allow
   adb shell am force-stop com.bollshii.droidagent
   ```
   `READ_LOGS` gibt die Logs aller Apps frei (ohne diese Berechtigung sieht die App nur ihre eigenen Logs), `DUMP` erlaubt `dumpsys`, `WRITE_SECURE_SETTINGS` erlaubt `settings put secure/global`.
5. Auf gerooteten Geräten: **Root verwenden** einschalten und **Root prüfen** antippen.

## Termux und ADB auf dem Handy

Mit Termux bekommt der Agent zwei weitere Werkzeuge:
- **`termux_shell`** führt Befehle in Termux aus, mit python, git, curl, ffmpeg und allen anderen Termux-Paketen (`pkg install`).
- **`adb_shell`** führt Befehle mit ADB-Shell-Rechten aus, über eine lokale ADB-Verbindung in Termux. Damit bedient der Agent das Handy selbst: `uiautomator dump` liest den Bildschirminhalt, `input tap/swipe/text` tippt und wischt, `screencap` macht Bildschirmfotos. Außerdem kann er `pm grant`, `settings put` und `cmd` ausführen. All das geht ohne PC und ohne Root.

Beide Werkzeuge fragen vor jedem Befehl wie `run_shell` nach Bestätigung, außer im automatischen Modus. Einrichtung: [DroidSetup](../DroidSetup/) → „Termux + ADB für DroidAgent“. Von Hand: Termux von GitHub installieren und in DroidAgent unter Einstellungen → Termux & ADB den Zugriff erlauben. Dann den dort angezeigten Befehl einmal in Termux ausführen und am PC `adb tcpip 5555` eingeben. „Verbindung testen“ zeigt, ob alles klappt. Nach einem Neustart des Handys muss `adb tcpip 5555` erneut ausgeführt werden. Alternativ koppelst du Termux einmal über Drahtloses Debugging.

## Remote Control (Fernsteuerung)

Mit dem Claude-Abo lässt sich der Agent auf dem Handy auch von einem anderen Gerät aus steuern, über die offizielle Remote-Control-Funktion von Claude Code. Einstellungen → Claude-Anbindung → **„Remote-Sitzung starten“** öffnet Termux und startet `claude remote-control`. Termux zeigt einen Link und mit der Leertaste einen QR-Code. In claude.ai/code oder der Claude-App erscheint die Sitzung als „DroidAgent (Gerätename)“. Beim ersten Start fragt Claude Code in Termux nach, ob Remote Control eingeschaltet und der Ordner vertraut werden soll: jeweils mit `y` bestätigen.

Die ferngesteuerten Sitzungen haben die DroidAgent-Werkzeuge (Dateien, Logs, Apps, Bildschirm über `adb_shell`). Freigaben für Aktionen bestätigst du auf dem Gerät, mit dem du steuerst. Solange Remote Control läuft, hält DroidAgent seine Werkzeuge mit einer Benachrichtigung bereit („Beenden“ stoppt alles). Hinweis: Während eine Sitzung verbunden ist, speichert Anthropic ihren Verlauf auf seinen Servern. Mit einem API-Key geht Remote Control nicht.

## Was ohne Root geht und was nicht

Android isoliert jede App. Ohne Root sieht der Agent:
- den internen Speicher (`/storage/emulated/0`), sobald „Alle Dateien“ erteilt ist (außer `Android/data` und `Android/obb` anderer Apps)
- Logs aller Apps und `dumpsys`, nachdem die ADB-Berechtigungen oben erteilt sind
- Shell-Befehle mit den Rechten der App (`getprop`, `pm list packages`, `df`, `ps`, `settings get` …)

Nur mit Root erreichbar: `/data`, die Daten anderer Apps, `/data/anr`, `/data/tombstones` und das Ändern von Systemdateien.

## Bauen

Voraussetzungen: JDK 17 und das Android SDK (Plattform 35). In `local.properties` den SDK-Pfad eintragen (`sdk.dir=C:/Pfad/zum/sdk`), dann:

```
./gradlew assembleRelease
```

Die fertige APK für die Installation entsteht mit `./gradlew assembleRelease` und wird automatisch nach `Build/DroidAgent.apk` im Hauptordner des Repos kopiert. Installieren mit `adb install -r ../Build/DroidAgent.apk` oder die Datei aufs Handy kopieren und öffnen („Unbekannte Apps installieren“ erlauben).

## Technik

- Kotlin, Jetpack Compose (Material 3), minSdk 26 (Android 8), targetSdk 35
- Claude-Abo: DroidAgent startet Claude Code in Termux (`claude -p` mit stream-json in beide Richtungen über eine lokale Verbindung) und lässt es zwischen den Anfragen weiterlaufen, nach 10 Minuten ohne Anfrage wird es beendet und beim nächsten Mal mit `--resume` fortgesetzt. DroidAgents Werkzeuge bekommt Claude Code als lokalen MCP-Server (127.0.0.1, zufälliger Token). Freigabe-Abfragen von Claude Code kommen über `--permission-prompt-tool` zurück in die App. Claude Code selbst läuft unverändert in Ubuntu (proot-distro), weil Anthropic keine Android-Version anbietet. Der Startbefehl lässt sich in den Einstellungen ändern.
- API-Key: Anbindung über das offizielle Anthropic Java SDK (`com.anthropic:anthropic-java`), Messages API (Beta-Namespace) mit Streaming und eigenem Agent-Loop auf dem Gerät, adaptivem Denken, Prompt-Caching und serverseitigen Refusal-Fallbacks (`fallbacks: "default"`; bei Haiku nicht verfügbar)
- Bilder: Android-Fotoauswahl (ohne Speicherberechtigung), Kamera über den FileProvider, Empfang über `ACTION_SEND`. Sie werden aufrecht gedreht, auf höchstens 1568 Pixel verkleinert und als JPEG (base64) vor dem Text in dieselbe Nachricht gelegt: als Bild-Block in stream-json für Claude Code bzw. im Java SDK.
- Remote Control: `remote.sh` schreibt `.mcp.json` (DroidAgents MCP-Server), `CLAUDE.md` (Hinweise zu den Handy-Werkzeugen) und eine Einstellungsdatei innerhalb von Ubuntu nach `/root/.droidagent-remote` und startet dort in einer sichtbaren Termux-Sitzung `claude remote-control`. Ein Vordergrunddienst (`specialUse`) hält den MCP-Server mit festem Port und Token bereit, damit die Sitzungen ihn auch nach einem Neustart der App wiederfinden.
- Der API-Key wird nur in den privaten SharedPreferences der App gespeichert.
- Der Chatverlauf liegt nur im Arbeitsspeicher und wird nicht dauerhaft gespeichert.

## Update aus der App

Unter **Einstellungen → Update** prüft die App die GitHub-Releases. Ist eine neuere Version da, lädt **„Jetzt aktualisieren“** die APK herunter und installiert sie.

- Beim ersten Mal fragt Android nach „Unbekannte Apps installieren“ und nach einer Bestätigung. Ab Android 12 laufen spätere Updates danach ohne Rückfrage durch.
- Ist „Beim Öffnen automatisch prüfen“ an, sucht die App bei jedem Öffnen nach einer neuen Version.
- Solange das Repo privat ist, braucht die App einen **GitHub-Token** zum Lesen der Releases. Du legst ihn auf github.com an: Settings → Developer settings → Fine-grained tokens, nur dieses Repo, Berechtigung „Contents: Read-only“. Dann trägst du ihn in der App ein. Er bleibt nur auf dem Handy gespeichert. Bei einem öffentlichen Repo ist kein Token nötig.
- Der Updater-Code liegt gemeinsam für alle Apps in `Shared/updater`.

## Automatischer Build bei jedem Push

Der Workflow [.github/workflows/build-droidagent.yml](../.github/workflows/build-droidagent.yml) baut die App bei jedem Push, der `DroidAgent/` ändert. Die APK erscheint als Artefakt im Actions-Tab und wird als `Build/DroidAgent.apk` zurück ins Repo committet.

Damit alle Builds denselben Signaturschlüssel haben (sonst lässt sich ein Update nicht über die installierte Version installieren), braucht das Repo vier Secrets unter **Settings → Secrets and variables → Actions**:

| Secret | Inhalt |
|---|---|
| `DROIDAGENT_KEYSTORE_BASE64` | Keystore als Base64 |
| `DROIDAGENT_KEYSTORE_PASSWORD` | Keystore-Passwort |
| `DROIDAGENT_KEY_ALIAS` | `droidagent` |
| `DROIDAGENT_KEY_PASSWORD` | Key-Passwort |

Fehlen die Secrets, baut der Workflow trotzdem und lädt die APK als Artefakt hoch, überschreibt `Build/DroidAgent.apk` aber nicht. Lokal liest Gradle den Schlüssel aus `DroidAgent/keystore.properties` (nicht im Git).

## Automatische Tests

Ein zweiter Job im selben Workflow startet einen Android-14-Emulator (Pixel 6) und führt die Gerätetests in [app/src/androidTest](app/src/androidTest) aus: Datei-Tools, Shell, Logcat, App-Liste, alle Tabs der Oberfläche und eine Anfrage an die Claude-API (ein ungültiger Key muss mit 401 abgelehnt werden). Danach startet er die App wie ein Benutzer und prüft, dass sie nicht abstürzt. Ergebnis, Screenshots und Logs landen in `Build/ci/` (`RESULT.md`).

Optional: Mit dem Secret `ANTHROPIC_API_KEY` läuft zusätzlich ein echter Agent-Durchlauf (der Agent legt eine Datei an). Das verursacht pro Push kleine API-Kosten.

## Sprachassistent

DroidAgent lässt sich wie Gemini oder Bixby als **digitaler Assistent** festlegen: In der App unter **Einstellungen → Sprachassistent → Als Standard-Assistent festlegen** im Menü „Digitaler Assistent“ DroidAgent auswählen. Auf Samsung-Geräten zusätzlich: Einstellungen → Erweiterte Funktionen → Seitentaste → Gedrückt halten → „Digitaler Assistent“.

Danach öffnet langes Drücken der Home- bzw. Seitentaste ein Assistenten-Fenster über der aktuellen App. Es hört sofort zu (Spracherkennung des Geräts), führt die Aufgabe mit allen Tools aus und antwortet gesprochen. Der Verlauf ist derselbe wie im Chat. Im Chat gibt es zusätzlich ein Mikrofon für die Spracheingabe.

**Gesprochene Antworten wie bei Gemini:** Wer per Sprache fragt, bekommt die Antwort auch gesprochen, im Assistenten-Fenster und im Chat. Die Sprachausgabe beginnt schon, während Claude noch schreibt, also Satz für Satz. Claude formuliert dann kurz und wie im Gespräch, ohne Markdown. Code wird nicht vorgelesen, und Musik wird währenddessen leiser gestellt. Danach hört DroidAgent automatisch wieder zu (Gesprächsmodus). Wer hineinspricht, unterbricht die Antwort. Einstellbar sind Sprechtempo und Stimme (Sprachausgabe des Systems).

**„Hey Bollshii“:** Unter Einstellungen → „Hey Bollshii“ einschalten. Die App hört dann im Hintergrund auf das Aktivierungswort (Dienst mit dauerhafter Benachrichtigung, nach Möglichkeit Offline-Spracherkennung) und öffnet das Assistenten-Fenster. „Hey Bollshii, wie voll ist mein Akku?“ führt den Auftrag gleich aus. Damit sich das Fenster aus dem Hintergrund öffnen darf, braucht die App „Über anderen Apps einblenden“. Für den Dauerbetrieb sollte sie außerdem vom Akku-Sparen ausgenommen sein. Das echte „Hey Google“ nutzt einen Stromspar-Chip, den nur Systemapps verwenden dürfen. DroidAgent hört daher über das normale Mikrofon mit, und das kostet mehr Akku. Standardmäßig hört es nur bei eingeschaltetem Display zu.

## Automatischer Modus

Standardmäßig handelt der Agent ohne Rückfragen: Er führt Änderungen sofort aus, und wenn etwas mehrdeutig ist, wählt er die naheliegendste Deutung und nennt sie kurz. Wer vorher gefragt werden möchte, schaltet unter Einstellungen → Agent „Vor Änderungen fragen“ ein.

## Automatischer Neustart

Unter Einstellungen → „Automatischer Neustart“ startet DroidAgent das Handy alle N Tage (Standard 3) zur gewählten Uhrzeit neu (Standard 4:00). Wird das Handy gerade benutzt, wartet der Neustart jeweils 30 Minuten. Nach jedem Neustart wird neu geplant. Android erlaubt normalen Apps keinen Neustart, nötig ist eines davon:

- **Root:** „Root verwenden“ einschalten.
- **Geräteinhaber (ohne Root):** `adb shell dpm set-device-owner com.bollshii.droidagent/.system.AdminReceiver`. Das geht nur, wenn auf dem Handy kein Konto angemeldet ist. Entfernen lässt es sich in der App mit „Geräteinhaber entfernen“.
- **Samsung:** Die eingebaute Funktion unter Einstellungen → Gerätewartung → Automatische Optimierung → Automatischer Neustart braucht keine App.

## Chat-Darstellung

Der Chat ist im Terminal-Stil gestaltet: `>` für deine Nachrichten, `⏺` für Antworten und Tool-Aufrufe (`⏺ Bash(ls -la)` mit `⎿`-Ergebniszeilen, antippen zum Aufklappen), rot/grüne Diffs bei Dateiänderungen, Markdown-Darstellung und Rückfragen mit nummerierten Optionen.

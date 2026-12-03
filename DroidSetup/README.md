# DroidSetup (Windows)

Windows-Programm, das die Apps aus diesem Repo per ADB auf das Handy bringt und einrichtet. Läuft auf Windows 10/11 ohne Installation. ADB lädt es beim ersten Start selbst von Google herunter.

Download: `Build/DroidSetup.exe` oder unter **Releases** (`droidsetup-v1.0.N`). Windows SmartScreen warnt bei unsignierten Programmen: „Weitere Informationen“ → „Trotzdem ausführen“.

## Funktionen

| Bereich | Was passiert |
|---|---|
| Gerät | Erkennt Handys per USB, koppelt und verbindet per WLAN (Drahtloses Debugging mit Kopplungscode). |
| 1. Apps installieren | DroidAgent und DroidIsland aus einem Ordner (Standard: der Ordner der EXE, also `Build/`) oder in der neuesten Version von GitHub. Termux und optional Termux:API kommen direkt aus den offiziellen Termux-Releases auf GitHub. |
| 2. DroidAgent-Rechte | READ_LOGS, WRITE_SECURE_SETTINGS, DUMP, Mikrofon, Benachrichtigungen, Nutzungsdaten, Alle Dateien, Über anderen Apps, Einstellungen ändern, Termux-Steuerung, „Eingeschränkte Einstellungen“ freigeben, Akku-Optimierung aus. |
| 3. DroidIsland aktivieren | Schaltet Bedienungshilfe und Benachrichtigungszugriff direkt ein. Das umgeht die Android-Sperre für Apps aus APK-Dateien. |
| 4. Termux + ADB | Termux installieren und starten, `adb tcpip 5555`, dann in Termux `allow-external-apps` setzen, `android-tools` installieren und `adb connect 127.0.0.1:5555`. Danach kann DroidAgent mit `adb_shell` das Handy selbst bedienen (tippen, wischen, Bildschirmfotos, Rechte setzen), ohne PC und ohne Root. |
| 5. Live-Scharnier (Galaxy Z Fold) | Setzt Samsungs interaktiven Fold-Hintergrund auf beiden Startbildschirmen und startet den Scharnier-Helfer aus der DroidIsland-APK als Shell-Benutzer. Damit laufen Island und Schleier beim Auf- und Zuklappen live mit. Ersetzt den Hintergrund des Startbildschirms und ist deshalb nicht Teil von „Alles einrichten“. |
| 6. Duo Fold Live + Shizuku | Installiert die neueste Version von [Duo Fold Live](https://github.com/joeconsorti/duo-fold-live) und [Shizuku](https://github.com/RikkaApps/Shizuku), startet Shizuku per ADB, gibt Duo Overlay-, Benachrichtigungs- und Akku-Rechte, schaltet seine Bedienungshilfe ein und öffnet es. Shizuku autorisieren, Hintergründe anwenden und die Animation einschalten geht danach in Duo am Handy. |
| ADB-Terminal | Beliebige adb-Befehle für das gewählte Gerät, Verlauf mit ↑/↓, Schnellknöpfe für Geräteinfo, Bildschirmfoto (in Bilder\DroidSetup), Fehler-Log, Apps, Akku, `tcpip 5555` und Neustart. |
| Updates | Beim Start und mit „Nach Updates suchen“: neue DroidSetup-Version von GitHub herunterladen, die laufende EXE austauschen und neu starten. Außerdem werden die App-Versionen auf dem Handy mit GitHub verglichen und veraltete Apps auf Wunsch aktualisiert. |

Bei „Alles einrichten“ laufen die Schritte 1 bis 4 nacheinander.

## GitHub-Token

Solange das Repo privat ist, braucht der Download von DroidAgent, DroidIsland und DroidSetup selbst einen Token. So erstellst du ihn: github.com → Settings → Developer settings → Fine-grained tokens, nur dieses Repo, Contents: Read-only. Er wird mit Windows-Verschlüsselung (DPAPI) nur für den aktuellen Windows-Benutzer gespeichert. Ohne Token funktionieren die Installation aus dem Ordner und Termux trotzdem.

## Nach einem Neustart des Handys

`adb tcpip 5555` gilt nur bis zum Neustart. Danach im Terminal-Tab auf „ADB-WLAN (tcpip 5555)“ drücken. Alternativ ohne PC: in den Entwickleroptionen „Drahtloses Debugging“ einschalten und Termux einmal koppeln (`adb pair 127.0.0.1:<Port> <Code>`). DroidAgent findet den Port danach selbst und schaltet Drahtloses Debugging bei Bedarf ein, wenn es WRITE_SECURE_SETTINGS hat.

Shizuku (Schritt 6) und der Scharnier-Helfer für DroidIsland (Schritt 5) enden ebenfalls mit dem Neustart. Dann Schritt 5 bzw. 6 erneut ausführen; der Fold-Hintergrund bleibt gesetzt.

## Bauen

`DroidSetup\build.cmd` kompiliert mit dem C#-Compiler des .NET Frameworks, der in jedem Windows enthalten ist, nach `Build\DroidSetup.exe`. Bei jedem Push auf `DroidSetup/**` baut GitHub Actions (`build-droidsetup.yml`, Windows-Runner) die EXE, committet sie nach `Build/` und veröffentlicht sie als Release.

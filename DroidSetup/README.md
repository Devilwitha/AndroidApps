# DroidSetup (Windows)

Windows-Programm, das die Apps aus diesem Repo per ADB auf das Handy bringt und einrichtet. Läuft auf Windows 10/11 ohne Installation. ADB lädt es beim ersten Start selbst von Google herunter.

Download: `Build/DroidSetup.exe` oder unter **Releases** (`droidsetup-v1.0.N`). Windows SmartScreen warnt bei unsignierten Programmen: „Weitere Informationen“ → „Trotzdem ausführen“.

## Funktionen

| Bereich | Was passiert |
|---|---|
| Gerät | Erkennt Handys per USB, koppelt und verbindet per WLAN (Drahtloses Debugging mit Kopplungscode). |
| 1. Apps installieren | DroidAgent, DroidIsland, DroidLink und DroidPlay aus einem Ordner (Standard: der Ordner der EXE, also `Build/`) oder in der neuesten Version von GitHub. Termux und optional Termux:API kommen direkt aus den offiziellen Termux-Releases auf GitHub. Optional [GameNative](https://github.com/utkarshdalal/GameNative) (Steam-, Epic-, GOG- und Amazon-Spiele für Windows auf dem Handy, Open Source): kommt aus den GitHub-Releases, etwa 550 MB. DroidSetup installiert es nur, wenn es fehlt oder veraltet ist, und lädt die APK nur bei einer neuen Version neu. Läuft nur auf ARM-Handys, nicht im x86-Emulator. Optional [Dolphin](https://dolphin-emu.org) (GameCube/Wii, offizielle APK über Dolphins Update-Dienst); DroidPlay startet GameCube- und Wii-Spiele darin. |
| APK-Datei installieren | Eigene APK-Dateien vom PC aufs Handy: Der Knopf unter „Apps“ öffnet den Explorer (mehrere Dateien auf einmal möglich), oder du ziehst die Dateien einfach auf das Fenster. Vorhandene Apps werden aktualisiert, Rechte aus dem Manifest gleich erteilt (`adb install -r -g`). Eine App aus mehreren Teilen (Ordner mit `base.apk` und `split_*.apk`) wählst du komplett aus, dann installiert DroidSetup die Teile zusammen (`adb install-multiple`). |
| 2. DroidAgent-Rechte | READ_LOGS, WRITE_SECURE_SETTINGS, DUMP, Mikrofon, Benachrichtigungen, Nutzungsdaten, Alle Dateien, Über anderen Apps, Einstellungen ändern, Termux-Steuerung, „Eingeschränkte Einstellungen“ freigeben, Akku-Optimierung aus. |
| 3. DroidIsland + DroidLink aktivieren | DroidIsland: schaltet Bedienungshilfe und Benachrichtigungszugriff direkt ein. Das umgeht die Android-Sperre für Apps aus APK-Dateien. DroidLink: Bedienungshilfe für die Steuerung vom PC, Bildschirmübertragung ohne Nachfrage (`PROJECT_MEDIA`), WRITE_SECURE_SETTINGS zum Schalten von Drahtlosem Debugging, Akku-Optimierung aus – wie „App aufs Handy + einrichten“ in DroidLink.exe. |
| 4. Termux + ADB | Termux installieren und starten, `adb tcpip 5555`, dann in Termux `allow-external-apps` setzen, `android-tools` installieren und `adb connect 127.0.0.1:5555`. Danach kann DroidAgent mit `adb_shell` das Handy selbst bedienen (tippen, wischen, Bildschirmfotos, Rechte setzen), ohne PC und ohne Root. |
| 5. Live-Scharnier (Galaxy Z Fold) | Setzt Samsungs interaktiven Fold-Hintergrund auf beiden Startbildschirmen und startet den Scharnier-Helfer aus der DroidIsland-APK als Shell-Benutzer. Damit laufen Island und Schleier beim Auf- und Zuklappen live mit. Ersetzt den Hintergrund des Startbildschirms und ist deshalb nicht Teil von „Alles einrichten“. |
| 6. Duo Fold Live + Shizuku | Installiert [Duo Fold Live](https://github.com/joeconsorti/duo-fold-live) und [Shizuku](https://github.com/RikkaApps/Shizuku), wenn sie fehlen oder veraltet sind. Gibt Duo die Shizuku-Freigabe (ohne Abfrage am Handy) und alle Rechte und startet Shizuku per ADB. Dann tippt es Duos Einrichtung am Handy durch: Hintergründe anwenden, Zustimmung, Animation an. Den beiden Zustimmungstexten stimmst du am PC zu. Zum Schluss koppelt es Shizuku mit „Kabelloses Debugging“ und richtet den Autostart ein. Auf Wunsch prüft ein Neustart-Test, ob Shizuku von selbst wieder startet. Das Handy muss dabei entsperrt und im WLAN sein. Danach folgt Schritt 7. |
| 7. Duo-Wächter in Termux | Installiert Termux:Boot (GitHub-Build, passend zu Termux), `android-tools` und `tmux` in Termux und legt `~/duo-guard.sh` und `~/.termux/boot/start-duo-guard` an. Der Wächter prüft jede Minute: Shizuku läuft (sonst Neustart über ADB), Duos Bedienungshilfe ist an (sonst einschalten, vorher „Eingeschränkte Einstellungen“ freigeben) und nicht abgestürzt (sonst aus und wieder ein), „Beim Zuklappen wach bleiben“ (`fold_lock_behavior_setting = stay_awake_on_fold_key`) und Duos Akku-Ausnahme. Ein offenes Bild-im-Bild-Fenster meldet er im Log, weil Duo dann pausiert. Shell-Rechte holt er sich über ADB (`127.0.0.1:5555`) oder über Shizuku: DroidSetup kopiert dafür `rish` aus der Shizuku-APK nach Termux und tippt die Freigabe für Termux in Shizuku an. So arbeitet er auch nach einem Neustart ohne PC. Gestartet wird er in einer tmux-Sitzung `duo-guard`, nach jedem Hochfahren von Termux:Boot. In Termux: pausieren `touch ~/.duo-guard-off`, fortsetzen `rm ~/.duo-guard-off`, Log `~/duo-guard.log`, live `tmux attach -t duo-guard`. |
| ADB-Terminal | Beliebige adb-Befehle für das gewählte Gerät, Verlauf mit ↑/↓, Schnellknöpfe für Geräteinfo, Bildschirmfoto (in Bilder\DroidSetup), Fehler-Log, Apps, Akku, `tcpip 5555` und Neustart. |
| DroidLink.exe | „DroidLink.exe für den PC laden“ legt das PC-Programm von [DroidLink](../DroidLink/) neben DroidSetup.exe (oder auf den Desktop) und startet es auf Wunsch. |
| Updates | Beim Start und mit „Nach Updates suchen“: neue DroidSetup-Version von GitHub herunterladen, die laufende EXE austauschen und neu starten. Außerdem werden die App-Versionen auf dem Handy mit GitHub verglichen und veraltete Apps auf Wunsch aktualisiert. |

Bei „Alles einrichten“ laufen die Schritte 1 bis 4 nacheinander.

## GitHub-Token

Solange das Repo privat ist, braucht der Download der eigenen Apps, von DroidLink.exe und von DroidSetup selbst einen Token. So erstellst du ihn: github.com → Settings → Developer settings → Fine-grained tokens, nur dieses Repo, Contents: Read-only. Er wird mit Windows-Verschlüsselung (DPAPI) nur für den aktuellen Windows-Benutzer gespeichert. Ohne Token funktionieren die Installation aus dem Ordner, Termux, GameNative und Dolphin trotzdem.

## Nach einem Neustart des Handys

`adb tcpip 5555` gilt nur bis zum Neustart. Danach im Terminal-Tab auf „ADB-WLAN (tcpip 5555)“ drücken. Alternativ ohne PC: in den Entwickleroptionen „Drahtloses Debugging“ einschalten und Termux einmal koppeln (`adb pair 127.0.0.1:<Port> <Code>`). DroidAgent findet den Port danach selbst und schaltet Drahtloses Debugging bei Bedarf ein, wenn es WRITE_SECURE_SETTINGS hat.

Shizuku startet nach Schritt 6 von selbst wieder. Shizuku ab 13.6 schaltet dazu nach dem Hochfahren „Kabelloses Debugging“ ein und verbindet sich mit seinem gekoppelten Schlüssel. Das klappt nur in einem WLAN, das beim Einrichten dauerhaft erlaubt wurde. Wenn Samsung Shizuku schlafen legt, fällt der Autostart aus. Dann unter Einstellungen → Akku → Hintergrundnutzungslimits → „Nie schlafende Apps“ Shizuku und Duo Fold Live hinzufügen. Wenn es trotzdem nicht klappt: Schritt 6 erneut ausführen. Installiert wird dabei nur, was fehlt oder veraltet ist.

Der Duo-Wächter (Schritt 7) startet nach jedem Hochfahren über Termux:Boot von selbst und arbeitet dann über Shizuku, bis Port 5555 wieder offen ist.

Der Scharnier-Helfer für DroidIsland (Schritt 5) endet mit dem Neustart. Dann Schritt 5 erneut ausführen; der Fold-Hintergrund bleibt gesetzt.

## Bauen

`DroidSetup\build.cmd` kompiliert mit dem C#-Compiler des .NET Frameworks, der in jedem Windows enthalten ist, nach `Build\DroidSetup.exe`. Bei jedem Push auf `DroidSetup/**` baut GitHub Actions (`build-droidsetup.yml`, Windows-Runner) die EXE, committet sie nach `Build/` und veröffentlicht sie als Release. Die Termux-Skripte aus `termux/` sind in die EXE eingebettet. Das dunkle Design teilt sich DroidSetup mit DroidLink.exe (`Shared/windows/DarkUi.cs`, wird mitkompiliert). Vorher testet `termux/test-duo-guard.sh` den Wächter gegen ein simuliertes Handy, und ein Android-Emulator führt Schritt 7 mit denselben adb-Befehlen aus (Ergebnis in `Build/ci-droidsetup/`).

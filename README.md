# AndroidApps

Fertige Apps liegen in [Build/](Build/) und als Download unter **Releases**. Jede App wird bei jedem Push automatisch gebaut, im Emulator getestet und veröffentlicht.

| App | Beschreibung | APK |
|---|---|---|
| [DroidAgent](DroidAgent/) | KI-Agent (Claude) für Android: Dateien ansehen, bearbeiten und erstellen, Logs analysieren, Shell, Apps und Gerät steuern | `Build/DroidAgent.apk` |
| [DroidLink](DroidLink/) | Handy-Bildschirm am Windows-PC zeigen und mit Maus, Tastatur und Controller steuern: App + `DroidLink.exe` (scrcpy über USB/WLAN-ADB oder eigene Übertragung). **Fernzugriff:** ADB von unterwegs über einen eigenen Server, APK + OBB installieren. **Nach dem Neustart:** stellt beim Öffnen wieder ein, was ein Neustart des Handys zurücksetzt. **PC steuern:** die App zeigt und steuert einen Windows-PC (Touch, Tastatur, Ton des PCs am Handy), im WLAN und unterwegs | `Build/DroidLink.apk`, `Build/DroidLink.exe` |
| [DroidPlay](DroidPlay/) | Emulator für Game Boy, Game Boy Color, GBA, DS und 3DS in einer App (libretro-Kerne, Touch-Steuerung, Controller, Spielstände) | `Build/DroidPlay.apk` |
| [DroidIsland](DroidIsland/) | Animierte Island im iPhone-Stil um die Frontkamera: Benachrichtigungen, Musik, Laden, Lautlos | `Build/DroidIsland.apk` |
| [DroidSetup](DroidSetup/) | Windows-Programm: ADB, Apps und Termux installieren, Rechte setzen, Termux-ADB für DroidAgent einrichten, ADB-Terminal, Selbst-Update | `Build/DroidSetup.exe` |

## Fremd-Quellcode mit eigenen Anpassungen

| Ordner | Inhalt | APK |
|---|---|---|
| [DuoFoldLive](DuoFoldLive/) | Duo Fold Live 3.6.0 (`org.duofold.live`, MIT) von [joeconsorti/duo-fold-live](https://github.com/joeconsorti/duo-fold-live), mit Korrektur für den Startbildschirm mit Google Discover. Herkunft und Änderungen in [UPSTREAM.md](DuoFoldLive/UPSTREAM.md) | `Build/DuoFoldLive.apk` |

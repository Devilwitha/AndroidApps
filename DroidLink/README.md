# DroidLink

Zeigt den Bildschirm des Handys auf dem Windows-PC und lässt dich ihn dort mit **Maus, Tastatur und Controller** steuern. Es besteht aus zwei Teilen:

- **DroidLink.apk** aufs Handy (Android 11+)
- **DroidLink.exe** auf den PC (Windows 10/11, läuft ohne Installation; SmartScreen: „Weitere Informationen“ → „Trotzdem ausführen“)

Beides gibt es unter **Releases** (`droidlink-v1.0.N`) und in `Build/`.

## Zwei Wege

| | scrcpy (USB oder WLAN-ADB) | DroidLink-Übertragung (WLAN oder USB) |
|---|---|---|
| Voraussetzung am Handy | USB-Debugging bzw. „Drahtloses Debugging“ (Entwickleroptionen) | nur die App; Android fragt bei jedem Start nach der Bildschirmaufnahme |
| Bild | H.264 über [scrcpy](https://github.com/Genymobile/scrcpy), sehr flüssig, geringe Verzögerung | JPEG-Bilder (720p–1080p, 24–60 fps einstellbar) |
| Ton | ja (Android 11+) | nein |
| Maus / Touch | ja | ja (Bedienungshilfe oder Shizuku) |
| Tastatur | ja, wahlweise als Hardware-Tastatur für Spiele | Text und Enter/Löschen über die Bedienungshilfe; alle Tasten mit Shizuku |
| Controller | ja, erscheint am Handy als echtes Gamepad | mit Shizuku: als echtes Gamepad (UHID), sonst nicht |

Für Spiele mit Controller ist scrcpy der beste Weg. Die DroidLink-Übertragung braucht dagegen keine Entwickleroptionen.

## Einrichtung

1. DroidLink.exe starten und **„Suchen“** drücken. Beim ersten Mal lädt es scrcpy (mit ADB, etwa 6 MB) von GitHub herunter.
2. Handy verbinden:
   - **USB:** Kabel anstecken, USB-Debugging an, am Handy „Zulassen“.
   - **WLAN-ADB mit QR-Code:** In DroidLink.exe **„Mit QR-Code koppeln“** drücken. Am Handy Entwickleroptionen → Drahtloses Debugging → „Gerät über QR-Code koppeln“ und den Code am PC scannen. In der App führt „Drahtloses Debugging öffnen (QR-Code)“ direkt dorthin. DroidLink.exe findet das Handy dann im WLAN (mDNS), koppelt es und verbindet sich. PC und Handy müssen im selben WLAN sein. Fragt Windows nach dem Netzwerkzugriff für adb, „Zulassen“ wählen.
   - **WLAN-ADB mit Kopplungscode:** Am Handy „Gerät mit Kopplungscode koppeln“. Adresse und Code in DroidLink.exe unter „Kopplung“ eintragen, dann mit der Adresse oben auf der Seite verbinden. Das Koppeln ist nur einmal nötig, egal auf welchem Weg.
   - **DroidLink-App:** In der App **„Übertragung starten“** antippen. DroidLink.exe findet sie im selben WLAN, die App zeigt eine PIN.
3. Optional **„App aufs Handy + einrichten“** (braucht USB oder WLAN-ADB): installiert die App und schaltet die Bedienungshilfe ein. Die Bildschirmaufnahme läuft danach ohne Nachfrage, und die App darf Drahtloses Debugging selbst ein- und ausschalten.
4. **„Mit scrcpy verbinden“** oder **„Mit DroidLink verbinden“**. Ein Doppelklick in der Liste wählt den passenden Weg.
5. Beenden mit **„■ Übertragung stoppen“**:
   - **Im Hauptfenster von DroidLink.exe** stoppt der Knopf alles, was von diesem PC läuft: scrcpy und die DroidLink-Fenster. Er ist nur aktiv, solange etwas überträgt.
   - **Im DroidLink-Fenster** steht der Knopf rechts in der Leiste. Er beendet die Aufnahme am Handy ganz. Schließt du nur das Fenster, wird getrennt, und die App bleibt bereit.
   - **Am Handy** gibt es den roten Knopf in der App und „Übertragung stoppen“ in der Benachrichtigung.

Für Tastatur-Kürzel und Controller in der DroidLink-Übertragung braucht die App [Shizuku](https://github.com/RikkaApps/Shizuku) (DroidSetup Schritt 6 richtet es ein). In der App einmal „Shizuku-Zugriff erlauben“ antippen.

## Steuerung im DroidLink-Fenster

- Linke Maustaste: tippen und wischen. Rechtsklick: Zurück. Mittelklick: Home. Mausrad: scrollen.
- Tastatur: Buchstaben kommen mit dem PC-Tastaturlayout als Text an. Enter, Löschen, Pfeile, Esc (= Zurück) und F-Tasten gehen ebenfalls. Strg+V fügt den Text der PC-Zwischenablage ein.
- Xbox-Controller (XInput) am PC: Sticks, Tasten, Trigger und Steuerkreuz.
- Leiste: Zurück, Home, Übersicht, Benachrichtigungen, Qualität (540p bis volle Auflösung, 24–60 fps), Vollbild (F11). Rechts: „■ Übertragung stoppen“.
- Über USB ohne WLAN: Ist das Handy per ADB verbunden, leitet DroidLink.exe die Übertragung über das Kabel weiter (`adb forward`). Dann ist keine PIN nötig.

## Technik

- **App** (Kotlin, Compose):
  - `StreamService`: MediaProjection → VirtualDisplay → ImageReader → JPEG, TCP-Server auf Port 50505 mit PIN. Verbindungen über `adb forward` (127.0.0.1) brauchen keine PIN. Die PC-Suche läuft per UDP auf Port 50506. Nur das jeweils neueste Bild wird gesendet, damit sich keine Verzögerung aufbaut.
  - `ControlService` (Bedienungshilfe): Gesten (`dispatchGesture`), Systemaktionen und Text in das gewählte Feld.
  - `InputUserService`: läuft über Shizuku als Shell-Benutzer und spielt echte Eingaben ein (`InputManager.injectInputEvent`). Für den Controller legt er über `/dev/uhid` ein HID-Gamepad mit der Xbox-360-Kennung an, so wie scrcpy.
- **DroidLink.exe** (C# 5, WinForms, eine Datei; gebaut mit dem csc der .NET Framework):
  - dunkles Design in den Farben der App (`Shared/windows/DarkUi.cs`, gemeinsam mit DroidSetup): Karten, Reiter, eigene Knöpfe, Listen und Meldungen, dunkle Titelleiste;
  - lädt scrcpy und startet es mit `--gamepad=uhid`, `--keyboard=sdk|uhid`, Bitrate, Größe, Bildrate, Ton und Display-aus;
  - koppelt und verbindet WLAN-ADB (`adb pair/connect`, `adb mdns services`);
  - Empfänger für die DroidLink-Übertragung mit XInput-Controller; Selbst-Update aus den GitHub-Releases.
- **Protokoll:** siehe `android/app/src/main/java/com/bollshii/droidlink/Protocol.kt`, in `DroidLink.cs` gespiegelt.
- **Tests:**
  - App: Ein Android-Emulator startet die Übertragung. Ein Python-Programm spielt den PC: Es empfängt Bilder, tippt auf das Testfeld der App (Bedienungshilfe) und drückt Home. Danach stoppt es die Übertragung vom PC aus. Der Test startet sie in der App neu und stoppt sie mit dem roten Knopf.
  - EXE: `DroidLink.exe --selftest` prüft gegen ein simuliertes Handy die Verbindung, die Bilder und alle Steuer-Nachrichten Byte für Byte, auch den Stopp.

## Bauen

- App: `cd android && gradlew assembleRelease` (JDK 17, Android SDK 35), Ergebnis `Build/DroidLink.apk`
- EXE: `windows\build.cmd`, Ergebnis `Build\DroidLink.exe`

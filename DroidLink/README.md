# DroidLink

Zeigt den Bildschirm des Handys auf dem Windows-PC und lässt dich ihn dort mit **Maus, Tastatur und Controller** steuern. Umgekehrt zeigt die App auch einen PC und steuert ihn, mit dem Ton des PCs am Handy ([PC steuern](#pc-steuern-das-handy-steuert-den-pc)). Es besteht aus zwei Teilen:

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

## Fernzugriff (unterwegs, ohne gleiches WLAN)

Das Handy hält über das Internet eine Verbindung zu einem PC, der immer läuft (dem **Server**). Dort ist es ein normales ADB-Gerät (`adb -s 127.0.0.1:47811 …`). Damit gehen APK und OBB installieren, Logcat, scrcpy und die `Install_*.bat` von Unreal, egal wo das Handy gerade ist (WLAN oder Mobilfunk). So kann auch Claude auf dem Server dein Spiel testen und aktualisieren, während du unterwegs bist.

1. **Server:** In DroidLink.exe auf dem Reiter „Fernzugriff“ **„Server starten“** drücken, oder `DroidLink.exe --hub` ausführen. Mit dem Haken „beim Anmelden starten“ (`--hub-autostart on`) startet er automatisch.
   - Port 47800 (TCP) muss aus dem Internet erreichbar sein. DroidLink.exe legt die Firewall-Regel an. Am Router den Port zum PC weiterleiten, ein Server mit fester IP braucht das nicht.
2. **Handy (DroidLink-App, Karte „Fernzugriff“):**
   - **„ADB über TCP einschalten“:** Beim ersten Mal einmal **koppeln**, ohne PC: „Koppeln starten“, dann in den Entwickleroptionen unter Drahtloses Debugging „Gerät mit Kopplungscode koppeln“ wählen und den Code in die Benachrichtigung von DroidLink eingeben. Das braucht ein WLAN, ein Hotspot genügt. Danach schaltet die App ADB über TCP auf Port 5555 selbst ein, auch nach jedem Neustart, sobald das Handy in einem WLAN ist. Danach bleibt es auch mobil an.
   - **Server eintragen:** Server-Adresse eintragen (`IP:47800`) und „Fernzugriff an“ einschalten. Die App zeigt einen **Code** wie `ABC-DEF`.
3. **Freigeben:** Am Server „Code freigeben …“ wählen oder `DroidLink.exe --hub-approve ABC-DEF` ausführen. Beim ersten ADB-Zugriff fragt Android noch „USB-Debugging zulassen?“, dort „Immer zulassen“ tippen.
4. **Ein anderer PC:** Auf dem Reiter „Fernzugriff“ unter „Von einem anderen PC aus“ die Server-Adresse eintragen und „Verbinden“. Das Handy fragt per Benachrichtigung, ob dieser PC zugreifen darf. Der PC bekommt dann einen eigenen lokalen Port (127.0.0.1:47841 …).

**APK + OBB:** Auf dem Reiter „Installieren“ (oder per Ziehen aufs Fenster) installiert DroidLink.exe APKs. Mehrere Teile werden als Split-APK installiert. OBB-Dateien kommen nach `/sdcard/Android/obb/<Paket>/`, alte OBBs derselben Art werden entfernt. Optional startet die App danach. Das klappt für jedes ADB-Gerät, auch für den Fernzugriff.

Kommandozeile (z. B. für Claude auf dem Server):

```
DroidLink.exe --hub-status                      Handys, wartende Freigaben, PCs
DroidLink.exe --hub-approve ABC-DEF             Handy oder PC freigeben
DroidLink.exe --install -s 127.0.0.1:47811 --launch Spiel.apk main.12.com.firma.spiel.obb
```

**Sicherheit:**
- Alles läuft über TLS. App und PCs merken sich den Schlüssel des Servers beim ersten Kontakt und lehnen später einen anderen ab.
- Jedes Handy und jeder PC hat ein eigenes Geheimnis. Neue Handys gibt der Server frei, neue PCs das Handy.
- ADB selbst fragt zusätzlich nach („USB-Debugging zulassen?“).
- Port 5555 ist am Handy in jedem Netz offen. Fremde Geräte bekommen ohne „Zulassen“ am Handy aber keinen Zugriff. Wer das nicht will, schaltet den Fernzugriff aus und startet das Handy neu.

## PC steuern (das Handy steuert den PC)

Die App zeigt den Bildschirm eines Windows-PCs. Du steuerst ihn mit Touch und Tastatur, und der Ton des PCs spielt am Handy. Das geht im WLAN und unterwegs über den Fernzugriff-Server.

1. **PC:** In DroidLink.exe auf dem Reiter **„PC freigeben“** „Freigabe starten“ drücken oder `DroidLink.exe --share` ausführen.
   - Mit dem Haken „Beim Anmelden an Windows starten“ ist der PC immer erreichbar.
   - Beim ersten Start fragt DroidLink, ob es die Windows-Firewall freigeben darf. Das ist für das WLAN nötig.
2. **Handy:** In der App auf der Karte **„PC steuern“** den PC antippen.
   - Im selben WLAN findet die App ihn selbst. Sonst die Adresse eintragen.
   - Beim ersten Mal fragt sie nach der **PIN**, die DroidLink.exe anzeigt. Danach verbindet sich das Handy ohne PIN.
3. **Unterwegs:** Mit dem Haken „Auch unterwegs über den Fernzugriff-Server“ meldet sich „PC freigeben“ beim Server an.
   - Das ist der Server auf diesem PC, sonst der unter „Von einem anderen PC aus“.
   - Die App zeigt den PC dann auch mobil an. Ist er im WLAN nicht erreichbar, nimmt sie von selbst den Weg über den Server.
   - Beim ersten Mal fragt das Handy, ob dieser PC sich anmelden darf.

| | Touch | Touchpad |
|---|---|---|
| Tippen | Klick an der Stelle | Klick am Zeiger |
| Ziehen | Ziehen mit gedrückter linker Taste | Zeiger bewegen |
| Halten | Rechtsklick | Halten und ziehen = Ziehen |
| Zwei Finger | Scrollen, tippen = Rechtsklick | Scrollen, tippen = Rechtsklick |
| Spreizen | Zoom; danach verschieben zwei Finger das Bild | Zoom; das Bild folgt dem Zeiger |

- **Tastatur:** Die Handy-Tastatur tippt Text, unabhängig vom Tastaturlayout des PCs.
  - Die Tastenleiste hat Esc, Tab, Strg, Alt, ⇧ und Win. Diese Tasten bleiben für die nächste Taste gedrückt, z. B. Strg + C.
  - Außerdem: Entf, Pfeile, Pos1/Ende, Bild↑/↓, F1–F12 und Druck.
  - Eine Bluetooth-Tastatur am Handy geht auch.
- **Ton:**
  - Beste Qualität: PCM, etwa 1,5 Mbit/s, Standard im WLAN.
  - Sparsam: ADPCM, etwa 0,4 Mbit/s, Standard über den Server.
  - Oder aus.
  - Geht die App in den Hintergrund, stoppen die Bilder, und der Ton läuft weiter. Die Benachrichtigung hat „Trennen“. Ohne Ton trennt die App nach einer Minute im Hintergrund.
- **Qualität:** Sparsam (960 px, 15 Bilder/s), Normal (1440 px, 30), Scharf (volle Auflösung, 30), Flüssig (1280 px, 60). Mehrere Monitore schaltest du in der Leiste um.
- **Menü „Mehr“:** PC jetzt sperren, PC beim Trennen sperren, Zoom zurücksetzen.

Grenzen:
- Den Sperrbildschirm und die Windows-Sicherheitsabfrage (UAC) kann niemand fernbedienen, das lässt Windows nur einem Systemdienst zu. Die App zeigt das an.
- Fenster mit Administratorrechten lassen sich nur steuern, wenn DroidLink.exe auch als Administrator läuft. Strg+Alt+Entf gibt es nicht.
- **Getrennte Remotedesktop-Sitzung:** Wenn das Remotedesktop-Fenster geschlossen wurde, ohne dich abzumelden (typisch bei einem Server), zeichnet Windows kein Bild.
  - „Bildschirm wecken“ in der App holt die Sitzung mit `tscon` an die Konsole des PCs. Das braucht Administratorrechte.
  - Eine neue Remotedesktop-Verbindung holt die Sitzung zurück.
  - Achtung: An der Konsole ist die Sitzung dann entsperrt.

Kommandozeile (z. B. für Claude auf dem PC):

```
DroidLink.exe --share-status       PIN, Fernzugriff-Server, gekoppelte Handys, laufende Verbindungen
DroidLink.exe --share-pin          neue PIN (gekoppelte Handys brauchen sie nicht)
DroidLink.exe --share-remove ID    gekoppeltes Handy entfernen
DroidLink.exe --share-kick | --share-stop | --share-autostart on|off
```

**Sicherheit:**
- Jeder PC hat einen eigenen TLS-Schlüssel (`share-cert.pfx`). Die App merkt ihn sich beim Koppeln und lehnt später einen anderen ab.
- Über den Server läuft die TLS-Verbindung durchgehend vom Handy bis zum PC. Der Server reicht nur Bytes weiter.
- Die PIN ist nur zum Koppeln nötig. Danach meldet sich das Handy mit einem eigenen Schlüssel an.
- Pro Verbindung gibt es 5 Versuche. Nach 10 falschen PINs sperrt der PC eine Minute.

## Nach dem Neustart

Ein Neustart des Handys setzt einiges zurück. Die Karte **„Nach dem Neustart“** ganz oben in der App prüft das bei jedem Öffnen und stellt es wieder ein. Mit „Jetzt prüfen“ geht es auch von Hand. Dafür nutzt sie die eigene ADB-Verbindung der App: Das Drahtlose Debugging muss an bleiben, ein WLAN ist nötig, und DroidLink muss einmal gekoppelt sein (siehe Fernzugriff). Neu koppeln ist nach einem Neustart nicht nötig, die App findet den neuen Port des Drahtlosen Debuggings selbst.

| Punkt | Was die App macht |
|---|---|
| ADB-Verbindung | Verbindet sich mit dem Drahtlosen Debugging (neuer Port per mDNS) und schaltet **ADB über TCP auf Port 5555** wieder ein. Danach geht `adb connect 127.0.0.1:5555` wieder, auch mobil. |
| The Division | Setzt `OVERRIDE_LANDSCAPE_ORIENTATION_TO_REVERSE_LANDSCAPE` und `OVERRIDE_ANY_ORIENTATION`, falls sie fehlen. `OVERRIDE_ANY_ORIENTATION_TO_USER` bleibt aus. Das geht mit `am compat … --no-kill`: Ein laufendes Spiel wird nicht beendet, die Änderung gilt dann ab dem nächsten Start. Das Spiel wird am Namen erkannt („division“). |
| Shizuku | Startet Shizuku mit seinem eigenen Startprogramm (`libshizuku.so`), wenn es nicht läuft. |
| Duo Fold Live | Erlaubt wieder „Über anderen Apps anzeigen“ und die Benachrichtigungen, falls nötig. Meldet die App nicht „Live hinge control active“, weil sie auf Shizuku wartet oder nicht läuft, beendet DroidLink sie und öffnet sie neu. Danach trägt es die Bedienungshilfe wieder ein (ein beendeter Dienst kann rausfliegen) und kehrt zu DroidLink zurück. Die Shizuku-Berechtigung wird nur geprüft. |
| DroidIsland | Trägt die Bedienungshilfe wieder ein, falls sie fehlt oder abgestürzt ist. |

Nicht installierte Apps werden übersprungen. Andere Bedienungshilfen bleiben unverändert.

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
- **Fernzugriff:**
  - Das Protokoll steht oben in `windows/Remote.cs` (Server `Hub`, PC-Seite `RemoteClient`, `ApkInstaller`). In der App sind es `Remote.kt`, `RemoteService.kt` und `SelfAdb.kt`.
  - Die App verbindet sich über [libadb-android](https://github.com/MuntashirAkon/libadb-android) (Apache-2.0) mit dem eigenen adbd. Es koppelt per SPAKE2 (spake2-android, LGPL-3.0) und nutzt TLS 1.3 über [Conscrypt](https://github.com/google/conscrypt) (Apache-2.0). Danach sendet die App `tcpip:5555`.
  - Server-Daten liegen in `%LOCALAPPDATA%\DroidLink\hub.txt`, das Protokoll in `hub.log`.
- **PC steuern:**
  - PC-Seite: `windows/Desk.cs` (Protokoll oben in der Datei, `DeskHost`, Sitzung, Anbindung an den Server), `windows/DeskNative.cs` (Bild per GDI `StretchBlt` mit Mauszeiger, Eingaben per `SendInput`, Ton per WASAPI-Loopback) und `windows/DeskUi.cs` (Reiter, `--share …`, Selbsttest).
  - Bilder: JPEG in Teilen zu 16 KB, damit der Ton dazwischen passt. Höchstens zwei Bilder sind unterwegs (Bestätigung der App), unveränderte Bilder werden nicht gesendet.
  - App: `DeskProtocol.kt` (Nachrichten, ADPCM, Tasten → Windows-Tastencodes), `Desk.kt` (Verbindung, Kopplung, Ton über AudioTrack, Suche), `DeskView.kt` (Bild auf eigenem Thread, Gesten, Tastatur), `DeskActivity.kt`, `DeskUi.kt` und `DeskService.kt`.
  - Der Server (`Remote.cs`) kennt dafür HOST, HDATA, DESKS und DESK.
- **Nach dem Neustart:** `Restore.kt` (Prüfungen als Shell-Benutzer über `SelfAdb.withShell`) und `RestoreUi.kt`. Die Shell-Ausgaben (`dumpsys platform_compat`, `dumpsys notification --noredact`, `enabled_accessibility_services`) werten Unit-Tests aus (`RestoreTest.kt`).
- **Tests:**
  - App: Ein Android-Emulator startet die Übertragung. Ein Python-Programm spielt den PC: Es empfängt Bilder, tippt auf das Testfeld der App (Bedienungshilfe) und drückt Home. Danach stoppt es die Übertragung vom PC aus. Der Test startet sie in der App neu und stoppt sie mit dem roten Knopf.
  - EXE: `DroidLink.exe --selftest` prüft gegen ein simuliertes Handy die Verbindung, die Bilder und alle Steuer-Nachrichten Byte für Byte, auch den Stopp. Außerdem prüft es den Fernzugriff-Server:
    - Freigabe mit Code, Daten hin und zurück und PC-Freigabe durch das Handy
    - einen geänderten Server-Schlüssel, offline und den Neustart
    - den Paketnamen aus der APK
  - Fernzugriff im Emulator: Ein Python-Ersatz des Servers (`android/ci/hub-standin.py`) gibt die App mit ihrem Code frei. Danach laufen echtes `adb shell`, die Installation einer APK und eine 30-MB-OBB durch den Tunnel.
    - Außerdem prüft der Test die Anfrage eines PCs („Erlauben“), das Bestätigen des App-Schlüssels (libadb) und das Wiederverbinden.
    - Da adbd im Emulator nicht über TCP lauscht, ersetzt dort `adb reverse` den Port 5555.
  - PC steuern im Emulator: Ein Python-Ersatz für `DroidLink.exe --share` (`android/ci/pc-standin.py`) sendet Testbild, Mauszeiger und einen 440-Hz-Ton.
    - Der Test koppelt mit der PIN, tippt, hält, zieht und schreibt. Er prüft jede Nachricht der App, die Qualitätswahl, „Bildschirm wecken“ und den Hintergrund (Ton ja, Bilder nein).
    - Danach verbindet er über den Server-Ersatz neu, mit derselben Kopplung und ADPCM-Ton.
    - `DroidLink.exe --selftest` prüft die PC-Seite mit einem simulierten Handy: PIN, Schlüssel, Bilder, Mauszeiger, Klick und Text in ein Testfenster, Ton, und den Weg über einen echten Server.
    - Die ADPCM-Referenz teilen sich beide Tests.
  - Nach dem Neustart im Emulator: Der Test setzt zurück, was ein Neustart zurücksetzt. DroidPlay vertritt dabei The Division, Shizuku (aus seinem GitHub-Release), Duo Fold Live und DroidIsland sind echt. Danach prüft er, ob die App alles wieder eingestellt hat: Ausrichtung, Shizuku-Start, Neustart von Duo Fold Live, Overlay, Benachrichtigungen und Bedienungshilfen.

## Bauen

- App: `cd android && gradlew assembleRelease` (JDK 17, Android SDK 35), Ergebnis `Build/DroidLink.apk`
- EXE: `windows\build.cmd`, Ergebnis `Build\DroidLink.exe`

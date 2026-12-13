# DroidPlay

Ein Emulator für Handheld-Konsolen in einer App: **Game Boy, Game Boy Color, Game Boy Advance, Nintendo DS und Nintendo 3DS**. DroidPlay ist eine eigene Oberfläche für die bewährten quelloffenen libretro-Emulatoren (dieselben, die RetroArch und Lemuroid nutzen). **GameCube- und Wii-Spiele** zeigt DroidPlay ebenfalls in der Bibliothek und startet sie in der Dolphin-App.

DroidPlay enthält keine Spiele, BIOS-Dateien oder Schlüssel. Spiele nur Sicherungen von Spielen, die du selbst besitzt.

## Systeme und Emulatoren

| System | Dateien | Kern (Standard) | Ausweichkern |
|---|---|---|---|
| Game Boy | `.gb` (auch `.zip`) | Gambatte | SameBoy |
| Game Boy Color | `.gbc` (auch `.zip`) | Gambatte | SameBoy |
| Game Boy Advance | `.gba` (auch `.zip`) | mGBA | – |
| Nintendo DS | `.nds` (auch `.zip`) | melonDS DS | DeSmuME |
| Nintendo 3DS | `.3ds`, `.cci`, `.cxi`, `.3dsx` (entschlüsselt) | Azahar | Citra, Panda3DS |
| GameCube | `.iso`, `.gcm`, `.rvz`, `.gcz`, `.wia`, `.ciso`, `.tgc`, `.dol`, `.elf` | Dolphin-App | – |
| Wii | `.iso`, `.wbfs`, `.rvz`, `.gcz`, `.wia`, `.wad`, `.dol`, `.elf` | Dolphin-App | – |

Die Kerne lädt DroidPlay beim ersten Spiel eines Systems selbst vom libretro-Server (passend zum Handy, meist arm64). In den Einstellungen lassen sich die Kerne vorab laden, aktualisieren, löschen und pro System umschalten. BIOS-Dateien sind nicht nötig. Wer eigene Dumps nutzen möchte, legt sie in `DroidPlay/system` (DS: `bios7.bin`, `bios9.bin`, `firmware.bin`; GBA: `gba_bios.bin`).

**GameCube und Wii** laufen in der offiziellen [Dolphin-App](https://dolphin-emu.org), dem bekanntesten GameCube/Wii-Emulator (Open Source). DroidPlay erkennt am Kopf der Datei, ob ein Spiel für GameCube oder Wii ist; beide nutzen oft dieselbe Endung. Andere `.iso`-Dateien, z. B. von der PlayStation, werden nicht angezeigt. Ein Antippen übergibt das Spiel an Dolphin, das es sofort startet. Steuerung, Grafik und Spielstände stellst du in Dolphin ein. Fehlt die App, lädt DroidPlay die offizielle APK von dolphin-emu.org und öffnet die Installation (oder den Play Store). DroidSetup kann sie ebenfalls mitinstallieren. Ein in DroidPlay eingebautes Dolphin kommt, sobald DroidPlays libretro-Unterbau Dolphins Grafik-Kontexte unterstützt (Branch `droidplay-gamecube`).

**3DS ist experimentell.** Azahar (der Nachfolger von Citra) braucht ein schnelles Handy mit OpenGL ES 3.2. DroidPlays Unterbau LibretroDroid kann nicht jede Funktion, die der 3DS-Kern anfragt. Startet ein 3DS-Spiel nicht, bietet DroidPlay „Mit anderer App öffnen“ an, z. B. für die eigenständige Azahar-App. Im Emulator-Test von CI lässt sich 3DS nicht prüfen, weil es Azahar nur für arm64 gibt.

## Bedienung

1. `DroidPlay.apk` aus den Releases installieren und öffnen.
2. **Zugriff erlauben** antippen und „Zugriff auf alle Dateien“ einschalten. DroidPlay liest die Spiele direkt aus dem Speicher, auch mehrere GB große 3DS-Dateien, ohne sie zu kopieren.
3. Die Spiele in den Ordner `ROMs` im internen Speicher legen (Unterordner gehen auch) oder unter „Ordner: Ändern“ einen anderen Ordner wählen, auch auf der SD-Karte.
4. Ein Spiel antippen. Beim ersten Spiel eines Systems wird der Kern geladen (1–40 MB).

Im Spiel:
- Tasten auf dem Bildschirm: Steuerkreuz, A/B (GB, GBA) bzw. A/B/X/Y (DS, 3DS), L/R, beim 3DS zusätzlich ZL/ZR und das Schiebepad, dazu Start und Select. Transparenz, Größe und Vibration sind einstellbar.
- DS und 3DS: Auf den unteren Bildschirm tippst du direkt. Im Hochformat sitzt das Bild oben und die Tasten darunter, im Querformat liegen die Tasten über dem Bild.
- Controller (Bluetooth/USB) funktionieren sofort. Sobald einer benutzt wird, verschwinden die Tasten auf dem Bildschirm.
- **❚❚** oder Zurück öffnet das Menü: Weiterspielen, drei Speicherplätze (Speichern/Laden), Vorspulen (2×, 4×), Tasten ein- und ausblenden, Neu starten und Beenden.
- Spielstände: Die Speicherstände der Spiele liegen in `DroidPlay/saves`, die Speicherplätze in `DroidPlay/states`. Beim Verlassen speichert DroidPlay automatisch und macht beim nächsten Start dort weiter (abschaltbar; nicht bei 3DS, weil die Stände dort sehr groß sind).

## Technik

- Kotlin, Jetpack Compose, minSdk 30 (Android 11), targetSdk 35, ABIs arm64-v8a und x86_64
- [LibretroDroid](https://github.com/Swordfish90/LibretroDroid) 0.14.0 (JitPack) als libretro-Frontend: lädt den Kern mit `dlopen`, rendert mit OpenGL ES 3, Audio über Oboe, Touch als libretro-Pointer (umgerechnet auf den Bildbereich), Spielstände über `serialize`/`unserialize`
- Kerne: Nightly-Builds von `buildbot.libretro.com/nightly/android/latest/<abi>/`, in den App-Daten gespeichert und schreibgeschützt markiert
- Kern-Optionen: DeSmuME `desmume_pointer_type=touch`, Azahar `citra_graphics_api=OpenGL`
- Die Tasten auf dem Bildschirm sind eine Compose-Ebene über dem `GLRetroView`. Stellen ohne Taste lassen Berührungen zum Spiel durch, Multitouch geht über die Ansichten hinweg.
- GameCube oder Wii: ISO/GCM über die Kennungen im Disc-Kopf, RVZ/WIA/GCZ über den Disc-Typ im Dateikopf, WBFS und WAD sind immer Wii. Bei DOL- und ELF-Programmen sucht DroidPlay wie Dolphin nach Zugriffen auf das Wii-Register HID4 (`NintendoDisc.kt`, mit Unit-Tests).
- Übergabe an Dolphin: expliziter Intent an `org.dolphinemu.dolphinemu/.ui.main.MainActivity` mit einer Content-URI aus DroidPlays FileProvider (Leserecht) und dem Pfad als `AutoStartFile` für ältere Versionen, in einer frischen Dolphin-Aufgabe. Die neueste Dolphin-Version liefert Dolphins Update-Dienst (`dolphin-emu.org/update/latest/beta`).
- In-App-Update aus den GitHub-Releases (Shared/updater) wie bei den anderen Apps

## Test (CI)

Bei jedem Push startet ein Android-Emulator (x86_64) die Release-APK mit frei lizenzierten Test-ROMs, die nur im Test geladen werden: [dmg-acid2 und cgb-acid2](https://github.com/mattcurrie) (MIT), [gba-tests](https://github.com/jsmolka/gba-tests) (MIT), [GodMode9i](https://github.com/DS-Homebrew/GodMode9i) (GPL-3.0) als DS-Programm und [FCE Ultra GX](https://github.com/dborth/fceugx) (GPL) in der GameCube- und der Wii-Version. Die Bibliothek muss die beiden FCE-Ultra-GX-Dateien als GameCube- bzw. Wii-Programm erkennen. Ohne Dolphin muss das Antippen die Installation anbieten. Danach installiert der Test die offizielle Dolphin-APK und prüft, ob DroidPlay das Spiel übergibt und Dolphin es startet. Für jedes System lädt die App den Kern selbst und muss ein Bild zeigen. Screenshots und Logs liegen in `Build/ci-droidplay/`.

## Lizenz

DroidPlay nutzt LibretroDroid (GPL-3.0) und steht deshalb selbst unter der GPL-3.0. Die Kerne haben eigene Lizenzen: Gambatte GPL-2.0, SameBoy MIT, mGBA MPL-2.0, melonDS DS GPL-3.0, DeSmuME GPL-2.0, Azahar GPL-2.0, Citra GPL-2.0, Panda3DS GPL-3.0. Gibst du die APK an andere weiter, muss der Quellcode unter der GPL mitgeliefert oder angeboten werden.

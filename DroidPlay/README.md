# DroidPlay

Ein Emulator für Nintendo-Konsolen in einer App: **Game Boy, Game Boy Color, Game Boy Advance, Nintendo DS, Nintendo 3DS, GameCube und Wii**. DroidPlay ist eine eigene Oberfläche für die bewährten quelloffenen libretro-Emulatoren (dieselben, die RetroArch und Lemuroid nutzen).

DroidPlay enthält keine Spiele, BIOS-Dateien oder Schlüssel. Spiele nur Sicherungen von Spielen, die du selbst besitzt.

## Systeme und Emulatoren

| System | Dateien | Kern (Standard) | Ausweichkern |
|---|---|---|---|
| Game Boy | `.gb` (auch `.zip`) | Gambatte | SameBoy |
| Game Boy Color | `.gbc` (auch `.zip`) | Gambatte | SameBoy |
| Game Boy Advance | `.gba` (auch `.zip`) | mGBA | – |
| Nintendo DS | `.nds` (auch `.zip`) | melonDS DS | DeSmuME |
| Nintendo 3DS | `.3ds`, `.cci`, `.cxi`, `.3dsx` (entschlüsselt) | Azahar | Citra, Panda3DS |
| GameCube | `.iso`, `.gcm`, `.rvz`, `.gcz`, `.wia`, `.ciso`, `.tgc`, `.dol`, `.elf` | Dolphin | – |
| Wii | `.iso`, `.wbfs`, `.rvz`, `.gcz`, `.wia`, `.wad`, `.dol`, `.elf` | Dolphin | – |

GameCube- und Wii-Spiele haben oft dieselbe Dateiendung. DroidPlay erkennt am Kopf der Datei, wozu ein Spiel gehört, so wie Dolphin selbst. Andere `.iso`-Dateien, z. B. von der PlayStation, werden nicht angezeigt.

Die Kerne lädt DroidPlay beim ersten Spiel eines Systems selbst vom libretro-Server (passend zum Handy, meist arm64). In den Einstellungen lassen sich die Kerne vorab laden, aktualisieren, löschen und pro System umschalten. BIOS-Dateien sind nicht nötig. Wer eigene Dumps nutzen möchte, legt sie in `DroidPlay/system` (DS: `bios7.bin`, `bios9.bin`, `firmware.bin`; GBA: `gba_bios.bin`).

**GameCube und Wii** laufen mit [Dolphin](https://dolphin-emu.org) als libretro-Kern (etwa 6 MB). Dazu lädt DroidPlay einmal Dolphins Systemdateien (etwa 3 MB, nach `DroidPlay/system/dolphin-emu/Sys`). Das sind Spieleinstellungen, Schriften und Dolphins eigener Ersatz für den DSP-Code, kein Nintendo-BIOS. Dolphin braucht ein schnelles Handy mit OpenGL ES 3. Anspruchsvolle Spiele laufen nur auf aktuellen Oberklasse-Handys flüssig, und beim ersten Start eines Spiels ruckelt es kurz, während Dolphin die Grafik vorbereitet.

**3DS ist experimentell.** Azahar (der Nachfolger von Citra) braucht ein schnelles Handy mit OpenGL ES 3.2. DroidPlays Unterbau LibretroDroid kann nicht jede Funktion, die der 3DS-Kern anfragt. Startet ein 3DS-Spiel nicht, bietet DroidPlay „Mit anderer App öffnen“ an, z. B. für die eigenständige Azahar-App. Im Emulator-Test von CI lässt sich 3DS nicht prüfen, weil es Azahar nur für arm64 gibt.

## Bedienung

1. `DroidPlay.apk` aus den Releases installieren und öffnen.
2. **Zugriff erlauben** antippen und „Zugriff auf alle Dateien“ einschalten. DroidPlay liest die Spiele direkt aus dem Speicher, auch mehrere GB große 3DS-Dateien, ohne sie zu kopieren.
3. Die Spiele in den Ordner `ROMs` im internen Speicher legen (Unterordner gehen auch) oder unter „Ordner: Ändern“ einen anderen Ordner wählen, auch auf der SD-Karte.
4. Ein Spiel antippen. Beim ersten Spiel eines Systems wird der Kern geladen (1–40 MB).

Im Spiel:
- Tasten auf dem Bildschirm: Steuerkreuz, A/B (GB, GBA) bzw. A/B/X/Y (DS, 3DS), L/R, beim 3DS zusätzlich ZL/ZR und das Schiebepad, dazu Start und Select. Transparenz, Größe und Vibration sind einstellbar.
- GameCube: Analogstick und Steuerkreuz links, großes A mit B, X, Y und dem C-Stick rechts, oben L, Z und R.
- Wii: In den Einstellungen und im Spielmenü wählst du die Steuerung: **Wiimote + Nunchuk** (Standard, für die meisten 3D-Spiele), **Wiimote quer** (z. B. Jump'n'Runs, Rennspiele) oder **Classic Controller**. Den Wiimote-Zeiger steuerst du, indem du auf das Bild tippst oder darüber wischst. „Schütteln“ ersetzt das Schütteln der Wiimote.
- DS und 3DS: Auf den unteren Bildschirm tippst du direkt. Im Hochformat sitzt das Bild oben und die Tasten darunter, im Querformat liegen die Tasten über dem Bild.
- Controller (Bluetooth/USB) funktionieren sofort. Sobald einer benutzt wird, verschwinden die Tasten auf dem Bildschirm.
- **❚❚** oder Zurück öffnet das Menü: Weiterspielen, drei Speicherplätze (Speichern/Laden), Vorspulen (2×, 4×), Tasten ein- und ausblenden, Neu starten und Beenden.
- Spielstände: Die Speicherstände der Spiele liegen in `DroidPlay/saves`, die Speicherplätze in `DroidPlay/states`. GameCube-Spiele speichern auf Dolphins Speicherkarte, Wii-Spiele im Wii-Speicher (`DroidPlay/saves/GC/User` bzw. `DroidPlay/saves/Wii/User`). Beim Verlassen speichert DroidPlay automatisch und macht beim nächsten Start dort weiter (abschaltbar; nicht bei 3DS, GameCube und Wii, weil die Stände dort sehr groß sind).

## Technik

- Kotlin, Jetpack Compose, minSdk 30 (Android 11), targetSdk 35, ABIs arm64-v8a und x86_64
- [LibretroDroid](https://github.com/Swordfish90/LibretroDroid) 0.14.0 (JitPack) als libretro-Frontend: lädt den Kern mit `dlopen`, rendert mit OpenGL ES 3, Audio über Oboe, Touch als libretro-Pointer (umgerechnet auf den Bildbereich), Spielstände über `serialize`/`unserialize`
- Kerne: Nightly-Builds von `buildbot.libretro.com/nightly/android/latest/<abi>/`, in den App-Daten gespeichert und schreibgeschützt markiert
- Kern-Optionen: DeSmuME `desmume_pointer_type=touch`, Azahar `citra_graphics_api=OpenGL`, Dolphin `dolphin_renderer=Hardware`, `dolphin_ir_mode=2` (Berührung steuert den Wiimote-Zeiger) und `dolphin_wiimote_default_device` (die gewählte Wii-Steuerung; im Spiel umschaltbar, Dolphin übernimmt sie sofort)
- Dolphin nimmt Eingaben erst an, wenn das Frontend einen Controller an den Anschluss setzt (`retro_set_controller_port_device`). DroidPlay setzt deshalb nach dem ersten Bild einen RetroPad an Anschluss 1, auf dem Emulations-Thread.
- Dolphins Systemdateien: `buildbot.libretro.com/assets/system/Dolphin.zip`, entpackt nach `DroidPlay/system`; Dolphin legt seinen Benutzerordner (Speicherkarte, Wii-Speicher, Shader-Cache) im Speicherstand-Ordner an.
- GameCube oder Wii: ISO/GCM über die Kennungen im Disc-Kopf, RVZ/WIA/GCZ über den Disc-Typ im Dateikopf, WBFS und WAD sind immer Wii. Bei DOL- und ELF-Programmen sucht DroidPlay wie Dolphin nach Zugriffen auf das Wii-Register HID4 (`NintendoDisc.kt`, mit Unit-Tests).
- Die Tasten auf dem Bildschirm sind eine Compose-Ebene über dem `GLRetroView`. Stellen ohne Taste lassen Berührungen zum Spiel durch, Multitouch geht über die Ansichten hinweg.
- In-App-Update aus den GitHub-Releases (Shared/updater) wie bei den anderen Apps

## Test (CI)

Bei jedem Push startet ein Android-Emulator (x86_64) die Release-APK mit frei lizenzierten Test-ROMs, die nur im Test geladen werden: [dmg-acid2 und cgb-acid2](https://github.com/mattcurrie) (MIT), [gba-tests](https://github.com/jsmolka/gba-tests) (MIT), [GodMode9i](https://github.com/DS-Homebrew/GodMode9i) (GPL-3.0) als DS-Programm und [FCE Ultra GX](https://github.com/dborth/fceugx) (GPL) in der GameCube- und der Wii-Version. Die Bibliothek muss die beiden FCE-Ultra-GX-Dateien als GameCube- bzw. Wii-Programm erkennen. Für jedes System lädt die App den Kern selbst und muss ein Bild zeigen. Screenshots und Logs liegen in `Build/ci-droidplay/`.

## Lizenz

DroidPlay nutzt LibretroDroid (GPL-3.0) und steht deshalb selbst unter der GPL-3.0. Die Kerne haben eigene Lizenzen: Gambatte GPL-2.0, SameBoy MIT, mGBA MPL-2.0, melonDS DS GPL-3.0, DeSmuME GPL-2.0, Azahar GPL-2.0, Citra GPL-2.0, Panda3DS GPL-3.0, Dolphin GPL-2.0 oder neuer. Gibst du die APK an andere weiter, muss der Quellcode unter der GPL mitgeliefert oder angeboten werden.

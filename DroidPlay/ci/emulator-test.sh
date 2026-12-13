#!/usr/bin/env bash
# Runs inside the Android emulator job: installs the release APK, copies freely licensed test ROMs
# (downloaded here, not part of the repo) and starts each system once. DroidPlay downloads the cores
# itself (x86_64 builds from the libretro buildbot). GameCube and Wii (homebrew FCE Ultra GX) are recognised
# and handed to the Dolphin app. Results and screenshots go to ci-out-play/.
set -u
OUT="$GITHUB_WORKSPACE/ci-out-play"
FAILED="$GITHUB_WORKSPACE/play-failed"
PKG=com.bollshii.droidplay
APK="$GITHUB_WORKSPACE/Build/DroidPlay.apk"
ROMS="$GITHUB_WORKSPACE/test-roms"
mkdir -p "$OUT" "$ROMS"
exec < /dev/null
log() { echo "$*" | tee -a "$OUT/status.txt"; }
shot() { timeout -k 5 30 adb shell screencap -p /sdcard/ci.png > /dev/null 2>&1 && timeout -k 5 30 adb pull /sdcard/ci.png "$OUT/$1.png" > /dev/null 2>&1; }
A() { timeout -k 5 "${TT:-60}" adb "$@"; }

A shell settings put global hide_error_dialogs 1 || true
# Android's one-time "Viewing full screen" hint would cover the game and catch the Back key.
A shell settings put secure immersive_mode_confirmations confirmed || true

# Test ROMs: dmg-acid2 / cgb-acid2 (MIT), gba-tests (MIT), GodMode9i (GPL-3.0, DS homebrew).
curl -fsSL -o "$ROMS/dmg-acid2.gb" https://github.com/mattcurrie/dmg-acid2/releases/download/v1.0/dmg-acid2.gb
curl -fsSL -o "$ROMS/cgb-acid2.gbc" https://github.com/mattcurrie/cgb-acid2/releases/download/v1.1/cgb-acid2.gbc
curl -fsSL -o "$ROMS/hello.gba" https://raw.githubusercontent.com/jsmolka/gba-tests/master/ppu/hello.gba
curl -fsSL -o "$ROMS/GodMode9i.nds" https://github.com/DS-Homebrew/GodMode9i/releases/download/v3.10.0/GodMode9i.nds
# GameCube and Wii: FCE Ultra GX (GPL), a homebrew program with a GameCube and a Wii build (both .dol).
FCEUGX=https://github.com/dborth/fceugx/releases/download/4.0.5
curl -fsSL -o "$ROMS/fceugx-gc.zip" "$FCEUGX/FCEUltraGX-4.0.5-GameCube.zip" && unzip -p "$ROMS/fceugx-gc.zip" fceugx-gc.dol > "$ROMS/fceugx-gc.dol"
curl -fsSL -o "$ROMS/fceugx-wii.zip" "$FCEUGX/FCEUltraGX-4.0.5-Wii.zip" && unzip -p "$ROMS/fceugx-wii.zip" apps/fceugx/boot.dol > "$ROMS/fceugx-wii.dol"
rm -f "$ROMS"/fceugx-*.zip
ls -la "$ROMS" > "$OUT/roms.txt"
# The same Game Boy ROM zipped, to check zip support.
(cd "$ROMS" && cp dmg-acid2.gb zip-test.gb && zip -q zip-test.zip zip-test.gb && rm zip-test.gb)

if ! TT=300 A install -r "$APK" > "$OUT/install.log" 2>&1; then
  log "FEHLER: Installation fehlgeschlagen"
  touch "$FAILED"
  exit 0
fi
A shell appops set --uid "$PKG" MANAGE_EXTERNAL_STORAGE allow || true
A shell mkdir -p /sdcard/ROMs/GB /sdcard/ROMs/DS /sdcard/ROMs/GC
A push "$ROMS/dmg-acid2.gb" "$ROMS/cgb-acid2.gbc" "$ROMS/hello.gba" "$ROMS/zip-test.zip" /sdcard/ROMs/GB/ > /dev/null
A push "$ROMS/GodMode9i.nds" /sdcard/ROMs/DS/ > /dev/null
A push "$ROMS/fceugx-gc.dol" "$ROMS/fceugx-wii.dol" /sdcard/ROMs/GC/ > /dev/null

# Library
A shell am start -W -n "$PKG/.MainActivity" > /dev/null
sleep 6
shot 1-bibliothek
A shell uiautomator dump /sdcard/ui.xml > /dev/null 2>&1 && A pull /sdcard/ui.xml "$OUT/bibliothek.xml" > /dev/null 2>&1
if grep -q 'dmg-acid2' "$OUT/bibliothek.xml" 2>/dev/null && grep -q 'GodMode9i' "$OUT/bibliothek.xml" 2>/dev/null; then
  log "OK: Bibliothek zeigt die Spiele"
else
  log "FEHLER: Bibliothek zeigt die Test-Spiele nicht"
  touch "$FAILED"
fi
# Both .dol files: one must be listed as GameCube, the other as Wii (told apart by their code, like Dolphin).
# The badge (GC/Wii) comes right before the game's name in the UI dump.
texts=$(grep -oE 'text="[^"]*"' "$OUT/bibliothek.xml" 2>/dev/null | tr '\n' ' ')
if echo "$texts" | grep -q 'text="GC" text="fceugx-gc"' && echo "$texts" | grep -q 'text="Wii" text="fceugx-wii"'; then
  log "OK: Bibliothek erkennt GameCube- und Wii-Programm"
else
  log "FEHLER: Bibliothek erkennt GameCube/Wii nicht"
  touch "$FAILED"
fi

# Tap the element whose text contains $1 (centre of its bounds, from a UI dump).
tap_text() {
  A shell uiautomator dump /sdcard/ui.xml > /dev/null 2>&1 && A pull /sdcard/ui.xml "$OUT/ui.xml" > /dev/null 2>&1 || return 1
  local b
  b=$(grep -o "text=\"[^\"]*$1[^\"]*\"[^>]*bounds=\"\[[0-9]*,[0-9]*\]\[[0-9]*,[0-9]*\]\"" "$OUT/ui.xml" | head -n1 | grep -o 'bounds="[^"]*"' | grep -o '[0-9]\+')
  [ -n "$b" ] || return 1
  set -- $b
  A shell input tap $(( ($1 + $3) / 2 )) $(( ($2 + $4) / 2 ))
}

# Starts a game and waits for its first frame (the core is downloaded first). $1 name, $2 path, $3 core, $4 required (1/0)
play() {
  local name=$1 path=$2 core=$3 required=$4
  A shell am force-stop "$PKG"
  A logcat -c || true
  A shell am start -n "$PKG/.MainActivity" --es play "$path" --es core "$core" > /dev/null
  local result="" i
  for i in $(seq 1 90); do
    sleep 2
    A logcat -d -s DroidPlay:* > "$OUT/log-$name.txt" 2>/dev/null
    if grep -q "Erstes Bild" "$OUT/log-$name.txt"; then result=ok; break; fi
    if grep -qE "LibretroDroid-Fehler|Start fehlgeschlagen" "$OUT/log-$name.txt"; then result=error; break; fi
  done
  sleep 8
  shot "spiel-$name"
  A logcat -d -s DroidPlay:* > "$OUT/log-$name.txt" 2>/dev/null
  local frames
  frames=$(grep -o 'Bilder: [0-9]*' "$OUT/log-$name.txt" | tail -n1)
  if [ "$result" = ok ]; then
    log "OK: $name läuft mit $core ${frames:+($frames)}"
  else
    if [ "$required" = 1 ]; then touch "$FAILED"; log "FEHLER: $name mit $core (${result:-kein Bild nach 180 s})"
    else log "INFO: $name mit $core nicht gestartet (${result:-kein Bild})"; fi
    A logcat -d > "$OUT/logcat-$name.txt" 2>/dev/null
  fi
}

play gb /sdcard/ROMs/GB/dmg-acid2.gb gambatte 1
# Menu over the running game (Back opens it)
A shell input keyevent KEYCODE_BACK
sleep 2
shot spiel-gb-menue
play gbc /sdcard/ROMs/GB/cgb-acid2.gbc gambatte 1
play gb-sameboy /sdcard/ROMs/GB/dmg-acid2.gb sameboy 0
play gb-zip /sdcard/ROMs/GB/zip-test.zip gambatte 1
play gba /sdcard/ROMs/GB/hello.gba mgba 1
play ds-melonds /sdcard/ROMs/DS/GodMode9i.nds melondsds 0
play ds-desmume /sdcard/ROMs/DS/GodMode9i.nds desmume 0
if ! grep -qE "^OK: ds-" "$OUT/status.txt"; then
  touch "$FAILED"
  log "FEHLER: kein DS-Kern hat das DS-Spiel gestartet"
fi
# Landscape picture of the GBA game
A shell settings put system accelerometer_rotation 0
A shell settings put system user_rotation 1
play gba-quer /sdcard/ROMs/GB/hello.gba mgba 0
A shell settings put system user_rotation 0

# Settings page (cores, controls)
A shell am force-stop "$PKG"
A shell am start -W -n "$PKG/.MainActivity" > /dev/null
sleep 4
tap_text "Einstellungen" && sleep 3 && shot 9-einstellungen
A logcat -d -b crash > "$OUT/crash.log" 2>/dev/null || true

# GameCube/Wii without the Dolphin app: tapping the game offers to install it.
A shell am force-stop "$PKG"
A shell am start -W -n "$PKG/.MainActivity" > /dev/null
sleep 4
if tap_text "fceugx-gc" && sleep 3 && A shell uiautomator dump /sdcard/ui.xml > /dev/null 2>&1 && A pull /sdcard/ui.xml "$OUT/dolphin-fehlt.xml" > /dev/null 2>&1   && grep -q 'Dolphin-App installieren' "$OUT/dolphin-fehlt.xml"; then
  log "OK: ohne Dolphin bietet DroidPlay die Installation an"
else
  log "FEHLER: kein Hinweis auf die fehlende Dolphin-App"
  touch "$FAILED"
fi
shot 10-dolphin-fehlt
A shell input keyevent KEYCODE_BACK
touch "$OUT/done"

# With the Dolphin app (official APK from Dolphin's update service): DroidPlay hands the game over and Dolphin
# starts it. Last and with short adb timeouts – Dolphin may be too much for the emulator's software OpenGL.
DOLPHIN_APK=$(curl -fsSL https://dolphin-emu.org/update/latest/beta | python3 -c 'import json,sys; print(next(a["url"] for a in json.load(sys.stdin)["artifacts"] if a["url"].endswith(".apk")))' 2>/dev/null)
if [ -n "$DOLPHIN_APK" ] && curl -fsSL -o "$ROMS/dolphin.apk" "$DOLPHIN_APK" && TT=300 A install -r "$ROMS/dolphin.apk" > "$OUT/dolphin-install.log" 2>&1; then
  log "OK: Dolphin-App installiert (${DOLPHIN_APK##*/})"
  TT=15 A shell am force-stop "$PKG"
  TT=15 A logcat -c || true
  timeout -k 5 120 adb logcat -v brief > "$OUT/logcat-dolphin.txt" 2>&1 &
  lc=$!
  TT=15 A shell am start -n "$PKG/.MainActivity" --es play /sdcard/ROMs/GC/fceugx-gc.dol > /dev/null
  result=""
  for i in $(seq 1 30); do
    sleep 3
    TT=10 A get-state > /dev/null 2>&1 || { result="Emulator antwortet nicht mehr"; break; }
    grep -q 'org.dolphinemu.dolphinemu/.activities.EmulationActivity' "$OUT/logcat-dolphin.txt" && { result=ok; break; }
  done
  [ "$result" = ok ] && sleep 10
  shot 11-dolphin-spiel
  kill "$lc" 2> /dev/null
  grep -iE 'DroidPlay|dolphin|ActivityTaskManager|AndroidRuntime|FATAL' "$OUT/logcat-dolphin.txt" | tail -n 400 > "$OUT/logcat-dolphin.tmp"
  mv "$OUT/logcat-dolphin.tmp" "$OUT/logcat-dolphin.txt"
  grep -q 'An Dolphin übergeben' "$OUT/logcat-dolphin.txt" && log "OK: DroidPlay übergibt das GameCube-Spiel an Dolphin"
  if [ "$result" = ok ]; then log "OK: Dolphin startet das Spiel (EmulationActivity)"
  else log "INFO: Dolphin hat das Spiel nicht gestartet (${result:-keine EmulationActivity nach 90 s})"; fi
else
  log "INFO: Dolphin-App nicht installiert ($(tail -n1 "$OUT/dolphin-install.log" 2>/dev/null))"
fi

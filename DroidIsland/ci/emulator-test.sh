#!/usr/bin/env bash
# Runs inside the Android emulator job: installs the release APK, enables the island and
# screenshots every animation into $GITHUB_WORKSPACE/ci-out-island.
set -u
OUT="$GITHUB_WORKSPACE/ci-out-island"
FAILED="$GITHUB_WORKSPACE/island-failed"
PKG=com.bollshii.droidisland
APK="$GITHUB_WORKSPACE/Build/DroidIsland.apk"
mkdir -p "$OUT"
# Hide system "not responding" dialogs of the freshly booted emulator (they would cover screenshots).
adb shell settings put global hide_error_dialogs 1 || true

shot() { sleep "$2"; adb exec-out screencap -p > "$OUT/$1.png"; }
demo() { adb shell am broadcast -a "$PKG.DEMO" --es type "$1" -p "$PKG" > /dev/null; }

if ! adb install -r "$APK" > "$OUT/install.log" 2>&1; then
  echo "Installation fehlgeschlagen" > "$OUT/status.txt"
  touch "$FAILED"
  exit 0
fi

# Emulate a punch-hole front camera (if the system image ships the overlay).
adb shell cmd overlay enable com.android.internal.display.cutout.emulation.hole || true
adb shell settings put secure enabled_accessibility_services "$PKG/$PKG.IslandAccessibilityService"
adb shell settings put secure accessibility_enabled 1
adb shell cmd notification allow_listener "$PKG/$PKG.IslandNotificationListener" || true
adb logcat -c || true

adb shell am start -W -n "$PKG/.MainActivity"
shot 1-einstellungen 4
adb shell input keyevent KEYCODE_HOME
shot 2-island-ruhe 3

demo notification; shot 3-benachrichtigung 1.5
sleep 4
demo charging; shot 4-laden 1.5
sleep 3
demo ringer; shot 5-lautlos 1.2
sleep 3
adb logcat -c || true
# Slow motion (6x), otherwise the transition is over before the first screenshot is taken.
# Glass style: cover phase ~4.2 s (hinge 0-95 deg), then the inner phase ~6 s (95-168 deg).
demo unfold-slow; shot 5b-aufklappen-1 1.2
shot 5b-aufklappen-2 1.2
shot 5b-aufklappen-3 1.4
shot 5b-aufklappen-4 1.4
shot 5b-aufklappen-5 1.8
shot 5b-aufklappen-6 1.8
sleep 4
demo fold-slow; shot 5c-zuklappen-1 1.5
shot 5c-zuklappen-2 1.8
shot 5c-zuklappen-3 1.8
adb logcat -d > "$OUT/logcat-aufklappen.txt" || true
sleep 4
demo media; shot 6-musik 1.5
demo expand; shot 7-musik-gross 1.5
sleep 9
adb shell cmd notification post -S bigtext -t "Echte Benachrichtigung" ci-test "Gepostet über die Shell - so erscheint eine echte Nachricht." > /dev/null || true
shot 8-echte-benachrichtigung 1.5

adb logcat -d -b crash > "$OUT/crash.log" || true
if ! adb shell pidof "$PKG" > /dev/null; then
  echo "DroidIsland läuft NICHT – vermutlich abgestürzt." > "$OUT/status.txt"
  touch "$FAILED"
elif grep -q "$PKG" "$OUT/crash.log"; then
  echo "DroidIsland ist während des Tests abgestürzt (siehe crash.log)." > "$OUT/status.txt"
  touch "$FAILED"
else
  echo "DroidIsland läuft, keine Abstürze." > "$OUT/status.txt"
fi
adb shell settings get secure enabled_accessibility_services >> "$OUT/status.txt" || true
touch "$OUT/done"
exit 0

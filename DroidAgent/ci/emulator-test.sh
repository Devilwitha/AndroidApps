#!/usr/bin/env bash
# Runs inside the Android emulator job (DroidAgent/ as working directory).
set -u
OUT="$GITHUB_WORKSPACE/ci-out"
FAILED="$GITHUB_WORKSPACE/test-failed"
PKG=com.bollshii.droidagent
mkdir -p "$OUT"
# Hide system "not responding" dialogs of the freshly booted emulator (they would cover screenshots).
adb shell settings put global hide_error_dialogs 1 || true
chmod +x gradlew

echo "== Instrumented tests =="
if ! ./gradlew connectedDebugAndroidTest --no-daemon \
    "-Pandroid.testInstrumentationRunnerArguments.apiKey=${ANTHROPIC_API_KEY:-}" > "$OUT/gradle-test.log" 2>&1; then
  touch "$FAILED"
fi
tail -60 "$OUT/gradle-test.log"

echo "== Launch the app like a user =="
adb logcat -c || true
adb install -r app/build/outputs/apk/debug/app-debug.apk
adb shell appops set "$PKG" MANAGE_EXTERNAL_STORAGE allow || true
adb shell am start -W -n "$PKG/.MainActivity"
sleep 8
adb exec-out screencap -p > "$OUT/app-start.png"
if adb shell pidof "$PKG" > /dev/null; then
  echo "App läuft nach dem Start (kein Absturz)." > "$OUT/app-running.txt"
else
  echo "App läuft NICHT – vermutlich abgestürzt." > "$OUT/app-running.txt"
  touch "$FAILED"
fi
echo "== Voice assistant =="
adb shell pm grant "$PKG" android.permission.RECORD_AUDIO || true
adb shell cmd role add-role-holder android.app.role.ASSISTANT "$PKG" > "$OUT/assistant-role.txt" 2>&1 || true
HOLDER=$(adb shell cmd role get-role-holders android.app.role.ASSISTANT | tr -d '\r')
if echo "$HOLDER" | grep -q "$PKG"; then
  echo "Standard-Assistent: ja ($HOLDER)" > "$OUT/assistant-role.txt"
else
  echo "Standard-Assistent: NEIN (Rolleninhaber: '$HOLDER') $(cat "$OUT/assistant-role.txt")" > "$OUT/assistant-role.txt"
  touch "$FAILED"
fi
adb shell input keyevent KEYCODE_HOME
sleep 2
# The assist key does what a long-press on the home or side key does: open the default assistant.
adb shell input keyevent KEYCODE_ASSIST
sleep 5
adb exec-out screencap -p > "$OUT/assistant.png"
if ! adb shell dumpsys activity activities | grep -q "AssistActivity"; then
  echo "Assistenten-Fenster wurde NICHT geöffnet." >> "$OUT/assistant-role.txt"
  touch "$FAILED"
fi

echo "== Wake word with command (\"Hey Bollshii, …\") =="
# What the wake word service does after hearing "Hey Bollshii, wie voll ist mein Akku": open the panel with the command.
# (inner quotes: adb shell would otherwise split the command at the spaces)
adb shell "am start -n $PKG/.voice.AssistActivity --ez wake true --es query 'wie voll ist mein Akku'" || true
sleep 6
adb exec-out screencap -p > "$OUT/wakeword.png"
if adb shell pidof "$PKG" > /dev/null; then
  echo "Aktivierungswort mit Auftrag: Fenster geöffnet, kein Absturz." >> "$OUT/assistant-role.txt"
else
  echo "Aktivierungswort mit Auftrag: App ABGESTÜRZT." >> "$OUT/assistant-role.txt"
  touch "$FAILED"
fi

adb logcat -d -b crash > "$OUT/crash.log" || true

# Never commit the API key, even if a log happened to contain it.
if [ -n "${ANTHROPIC_API_KEY:-}" ]; then
  for f in "$OUT"/*.log "$OUT"/*.txt; do [ -f "$f" ] && sed -i "s/${ANTHROPIC_API_KEY}/***/g" "$f"; done
fi
touch "$OUT/done"
exit 0

#!/usr/bin/env bash
# Runs inside the Android emulator job (DroidAgent/ as working directory).
set -u
OUT="$GITHUB_WORKSPACE/ci-out"
FAILED="$GITHUB_WORKSPACE/test-failed"
PKG=com.bollshii.droidagent
mkdir -p "$OUT"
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
adb logcat -d -b crash > "$OUT/crash.log" || true

# Never commit the API key, even if a log happened to contain it.
if [ -n "${ANTHROPIC_API_KEY:-}" ]; then
  for f in "$OUT"/*.log "$OUT"/*.txt; do [ -f "$f" ] && sed -i "s/${ANTHROPIC_API_KEY}/***/g" "$f"; done
fi
touch "$OUT/done"
exit 0

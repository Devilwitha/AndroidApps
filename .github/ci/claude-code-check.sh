#!/usr/bin/env bash
# Runs inside the Android emulator job (repository root as working directory): installs Termux and, exactly like
# DroidAgent's button "Claude Code installieren" (assets/claude/setup.sh), Ubuntu via proot-distro and the official
# Claude Code – without the sign-in. Then DroidAgent's instrumented test ClaudeCodeTermuxTest drives Claude Code.
set -u
OUT="$PWD/ci-out-claude"
mkdir -p "$OUT"
# Files only, no terminal input: after the passed test the emulator froze twice and a line written to the job's
# output vanished. The workflow prints log.txt, decides by status.txt and uploads this folder.
exec < /dev/null >> "$OUT/console.txt" 2>&1
log() { echo "$*" >> "$OUT/log.txt"; echo "$*"; }
TH=/data/data/com.termux/files/home
TP=/data/data/com.termux/files/usr
# Runs a bash command as the Termux app (the GitHub build of Termux is debuggable, so run-as works). No quotes inside.
# TT: time limit in seconds (default 600), so a hanging adb cannot block the job until its timeout.
T() {
  timeout -k 10 "${TT:-600}" adb shell "run-as com.termux env -i HOME=$TH PREFIX=$TP PATH=$TP/bin TMPDIR=$TP/tmp LANG=en_US.UTF-8 TERM=dumb DEBIAN_FRONTEND=noninteractive $TP/bin/bash -c '$1'"
}
finish() {
  # Result first, then the extras (they can hang on a frozen emulator).
  echo "$1" > "$OUT/status.txt"
  log "$1"
  timeout -k 5 60 adb logcat -d -b crash > "$OUT/crash.log" 2>/dev/null || true
  if timeout -k 5 60 adb shell screencap -p /sdcard/ci-screen.png > /dev/null 2>&1; then
    timeout -k 5 60 adb pull /sdcard/ci-screen.png "$OUT/screen.png" > /dev/null 2>&1 || true
  fi
  touch "$OUT/done"
  exit 0
}

timeout -k 5 60 adb shell settings put global hide_error_dialogs 1 || true

log "== Termux (GitHub, x86_64) =="
url=$(gh api repos/termux/termux-app/releases/latest --jq '.assets[].browser_download_url' | grep -E 'x86_64\.apk$' | head -n1)
log "$url"
curl -fsSL -o termux.apk "$url" || finish "FEHLER: Termux-Download"
timeout -k 10 300 adb install -r -g termux.apk >> "$OUT/log.txt" 2>&1 || finish "FEHLER: Termux-Installation"
timeout -k 5 60 adb shell am start -n com.termux/.app.TermuxActivity >> "$OUT/log.txt" 2>&1
ok=""
for i in $(seq 1 120); do
  if timeout -k 5 30 adb shell run-as com.termux ls files/usr/bin/bash > /dev/null 2>&1; then ok=1; break; fi
  sleep 2
done
[ -n "$ok" ] || finish "FEHLER: Termux-Grundsystem wurde nicht installiert"
sleep 5
T "mkdir -p ~/.termux && echo allow-external-apps=true >> ~/.termux/termux.properties && tail -n 1 ~/.termux/termux.properties" >> "$OUT/log.txt" 2>&1
# Termux reads termux.properties when it starts: restart it so RUN_COMMAND from DroidAgent is allowed.
timeout -k 5 60 adb shell am force-stop com.termux

log "== setup.sh (ohne Anmeldung) =="
b64=$(base64 -w0 DroidAgent/app/src/main/assets/claude/setup.sh)
start=$(date +%s)
TT=1500 T "mkdir -p ~/.droidagent && echo $b64 | base64 -d > ~/.droidagent/setup.sh && DROIDAGENT_NO_LOGIN=1 bash ~/.droidagent/setup.sh < /dev/null" > "$OUT/setup.txt" 2>&1
log "setup.sh: $(( $(date +%s) - start )) s"
grep -E "newly installed|Need to get|After this operation" "$OUT/setup.txt" >> "$OUT/log.txt"
tail -n 12 "$OUT/setup.txt" >> "$OUT/log.txt"
grep -q "Fertig" "$OUT/setup.txt" || finish "FEHLER: setup.sh ist nicht durchgelaufen (siehe setup.txt)"

log "== DroidAgent: ClaudeCodeTermuxTest =="
cd DroidAgent
chmod +x gradlew
if timeout -k 30 1800 ./gradlew connectedDebugAndroidTest --no-daemon \
    -Pandroid.testInstrumentationRunnerArguments.class=com.bollshii.droidagent.ClaudeCodeTermuxTest \
    -Pandroid.testInstrumentationRunnerArguments.claudeCodeTermux=true > "$OUT/gradle-test.log" 2>&1; then
  result="OK: Claude Code läuft in Termux und spricht mit DroidAgent"
else
  result="FEHLER: ClaudeCodeTermuxTest (siehe gradle-test.log und claude-code-termux.txt)"
fi
cd ..
find DroidAgent/app/build/outputs -name 'claude-code-termux.txt' -exec cp {} "$OUT/" \; 2>/dev/null || true
find DroidAgent/app/build/outputs/androidTest-results -name 'TEST-*.xml' -exec grep -h -A15 '<failure' {} + > "$OUT/failure.txt" 2>/dev/null || true
cat "$OUT/claude-code-termux.txt" >> "$OUT/log.txt" 2>/dev/null
finish "$result"

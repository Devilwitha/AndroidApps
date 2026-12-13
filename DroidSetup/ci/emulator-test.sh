#!/usr/bin/env bash
# Runs inside the Android emulator job: does on the phone what DroidSetup's step 7 (Duo-Wächter) does, with the same
# adb commands as DroidSetup.exe, and checks the result: Termux + Termux:Boot, adb + tmux in Termux, Termux's adb on
# port 5555, rish from the Shizuku APK authorized in Shizuku, the scripts copied into Termux, the guard started from
# Termux's terminal, repairing settings over ADB and over Shizuku, and starting again after a reboot (Termux:Boot).
# Duo Fold Live itself is not installed (it is built for the Galaxy Z Fold); the guard repairs its settings anyway.
set -u
OUT="$PWD/ci-out-setup"
FAILED="$PWD/setup-failed"
mkdir -p "$OUT"
exec < /dev/null >> "$OUT/console.txt" 2>&1
log() { echo "$*" >> "$OUT/status.txt"; echo "$*"; }
ok() { log "OK: $*"; }
fail() { log "FEHLER: $*"; touch "$FAILED"; }
A() { timeout -k 5 "${TT:-120}" adb "$@"; }
TH=/data/data/com.termux/files/home
TP=/data/data/com.termux/files/usr
DUO_A11Y=org.duofold.live/org.duofold.live.StandaloneService
# DroidSetup's TermuxRun: a bash command as the Termux app through run-as (no quotes inside).
T() { timeout -k 10 "${TT:-600}" adb shell "run-as com.termux env -i HOME=$TH PREFIX=$TP PATH=$TP/bin TMPDIR=$TP/tmp LANG=en_US.UTF-8 TERM=dumb DEBIAN_FRONTEND=noninteractive $TP/bin/bash -c '$1'"; }
# DroidSetup's PushFileToTermux: $1 local file, $2 path below ~, $3 mode.
push() {
  local tmp target dir
  tmp=/data/local/tmp/droidsetup-$(basename "$2"); target=$TH/$2; dir=${target%/*}
  A push "$1" "$tmp" > /dev/null && A shell chmod 644 "$tmp"
  A shell "cat $tmp | run-as com.termux sh -c 'mkdir -p $dir && rm -f $target && (cp $tmp $target 2>/dev/null || cat > $target) && chmod $3 $target'"
  A shell rm -f "$tmp"
  A shell run-as com.termux ls -l "$target" >> "$OUT/files.txt" 2>&1
}
# DroidSetup's TermuxAppStart / TermuxAppWait: a script typed into Termux's terminal, so it runs inside the app.
app_start() { # $1 name, $2 body
  local p=$TH/.droidsetup/$1
  printf '#!/data/data/com.termux/files/usr/bin/sh\n(\n%s\n) > %s.out 2>&1\ntouch %s.done\n' "$2" "$p" "$p" > "helper-$1"
  push "helper-$1" ".droidsetup/$1" 700
  T "rm -f $p.out $p.done" > /dev/null
  A shell input keyevent 224
  A shell am start -n com.termux/.app.TermuxActivity > /dev/null 2>&1
  sleep 2
  A shell input text "$p"
  A shell input keyevent 66
}
app_wait() { # $1 name, $2 seconds, [$3 command run each second] – prints the output, fails if it did not finish
  local i
  for i in $(seq 1 "$2"); do
    if T "test -f $TH/.droidsetup/$1.done" > /dev/null 2>&1; then T "cat $TH/.droidsetup/$1.out"; return 0; fi
    [ -n "${3:-}" ] && eval "$3"
    sleep 1
  done
  T "cat $TH/.droidsetup/$1.out" 2>/dev/null
  return 1
}
shot() { A shell screencap -p /sdcard/ci.png > /dev/null 2>&1 && A pull /sdcard/ci.png "$OUT/$1.png" > /dev/null 2>&1; }
dump() { A shell uiautomator dump /sdcard/ui.xml > /dev/null 2>&1 && A pull /sdcard/ui.xml "$OUT/ui.xml" > /dev/null 2>&1; }
# Centre of the first element whose text matches the regex $1 ("x y"), from the last dump.
centre() {
  local b
  b=$(grep -oE "text=\"($1)\"[^>]*bounds=\"\[[0-9]+,[0-9]+\]\[[0-9]+,[0-9]+\]\"" "$OUT/ui.xml" | head -n1 | grep -o 'bounds="[^"]*"' | grep -o '[0-9]\+')
  [ -n "$b" ] || return 1
  set -- $b
  echo "$(( ($1 + $3) / 2 )) $(( ($2 + $4) / 2 ))"
}
now() { T "date +%s" 2>/dev/null | tr -dc 0-9; }
beat() { T "cat ~/.duo-guard.alive 2>/dev/null" 2>/dev/null | tr -dc 0-9; }
started_since() { # $1 time, $2 seconds
  local i b
  for i in $(seq 1 "$2"); do sleep 1; b=$(beat); [ -n "$b" ] && [ "$b" -ge "$1" ] && return 0; done
  return 1
}
setting() { A shell settings get "$1" "$2" | tr -d '\r'; }
port5555() { A shell "cat /proc/net/tcp /proc/net/tcp6 2>/dev/null | grep -i ':15B3 .* 0A '" | grep -q .; }
apk() { # $1 repo, $2 regex of the asset name, $3 file
  local url
  url=$(gh api "repos/$1/releases/latest" --jq '.assets[].browser_download_url' | grep -E "$2" | head -n1)
  echo "$url" >> "$OUT/apps.txt"
  [ -n "$url" ] && curl -fsSL -o "$3" "$url"
}
finish() {
  A logcat -d -b crash > "$OUT/crash.log" 2>/dev/null || true
  T "cat ~/duo-guard.log" > "$OUT/duo-guard.log" 2>&1 || true
  touch "$OUT/done"
  exit 0
}

A shell settings put global hide_error_dialogs 1 || true
A shell settings put secure immersive_mode_confirmations confirmed || true

# --- screenshot as the button in DroidSetup.exe takes it: exec-out with the phone's error output dropped
# (foldables print a warning that would otherwise end up in the PNG); the file must start with the PNG signature.
A exec-out "screencap -p 2>/dev/null" > "$OUT/screencap.png" 2>/dev/null
if [ "$(head -c 8 "$OUT/screencap.png" | od -An -tx1 | tr -d ' ')" = "89504e470d0a1a0a" ]; then ok "Bildschirmfoto wie DroidSetup.exe ist ein sauberes PNG ($(stat -c %s "$OUT/screencap.png") Bytes)"
else fail "Bildschirmfoto wie DroidSetup.exe ist kein PNG"; fi
rm -f "$OUT/screencap.png"

# --- apps (DroidSetup: Termux from step 1, Termux:Boot and Shizuku from steps 6/7)
apk termux/termux-app 'x86_64\.apk$' termux.apk || { fail "Termux-Download"; finish; }
apk termux/termux-boot 'github.*\.apk$' termux-boot.apk || { fail "Termux:Boot-Download"; finish; }
apk RikkaApps/Shizuku '\.apk$' shizuku.apk || { fail "Shizuku-Download"; finish; }
for f in termux termux-boot shizuku; do
  TT=300 A install -r -g "$f.apk" >> "$OUT/install.txt" 2>&1 || fail "Installation $f"
done
A shell am start -n com.termux/.app.TermuxActivity > /dev/null
ready=""
for i in $(seq 1 120); do
  if A shell run-as com.termux ls $TP/bin/apt > /dev/null 2>&1; then ready=1; break; fi
  sleep 2
done
[ -n "$ready" ] && ok "Termux (GitHub) eingerichtet, run-as geht" || { fail "Termux-Grundsystem fehlt"; finish; }
sleep 5

# --- step 7
# DroidSetup TermuxPackage: Termux up to date first (new packages need its current libraries), then the package.
O="-y -q -o Dpkg::Options::=--force-confnew"
TT=1200 T "adb version > /dev/null 2>&1 || (apt-get update -q && apt-get $O upgrade && apt-get $O install android-tools)" > "$OUT/apt.txt" 2>&1
TT=900 T "tmux -V > /dev/null 2>&1 || (apt-get update -q && apt-get $O upgrade && apt-get $O install tmux)" >> "$OUT/apt.txt" 2>&1
if T "adb version && tmux -V" > "$OUT/versions.txt" 2>&1; then ok "adb und tmux laufen in Termux ($(head -n1 "$OUT/versions.txt" | tr -d '\r'))"
else fail "adb/tmux in Termux: $(tr '\n' ' ' < "$OUT/versions.txt" | cut -c1-200)"; finish; fi
A shell monkey -p com.termux.boot -c android.intent.category.LAUNCHER 1 > /dev/null 2>&1
sleep 3
A shell input keyevent 3
for p in com.termux com.termux.boot org.duofold.live; do A shell dumpsys deviceidle whitelist +$p > /dev/null 2>&1; done
A shell settings put system fold_lock_behavior_setting stay_awake_on_fold_key

# Termux's adb on the phone itself (DroidSetup TermuxAdb): port 5555, then connect from inside the Termux app.
port5555 && log "Port 5555 war schon offen" || {
  log "tcpip 5555: $(A tcpip 5555 2>&1 | tr '\n' ' ')"
  sleep 3; TT=60 A wait-for-device
}
log "nach tcpip: service.adb.tcp.port=$(A shell getprop service.adb.tcp.port | tr -d '\r') Port 5555 offen: $(port5555 && echo ja || echo nein)"
app_start adb-verbinden "adb kill-server
adb start-server
for i in \$(seq 1 45); do
  adb connect 127.0.0.1:5555
  adb devices | grep -q '^127.0.0.1:5555[[:space:]]*device' && break
  sleep 2
done
adb devices
adb -s 127.0.0.1:5555 shell id -un"
app_wait adb-verbinden 120 'dump; if xy=$(centre "Always allow from this computer|Immer von diesem Computer zulassen"); then A shell input tap $xy; sleep 1; dump; fi; if xy=$(centre "Allow|ALLOW|Zulassen"); then A shell input tap $xy; fi' > "$OUT/adb-verbinden.txt"
if grep -qE '^127\.0\.0\.1:5555[[:space:]]+device' "$OUT/adb-verbinden.txt"; then ok "Termux ist mit ADB verbunden (in der Termux-App, $(tail -n1 "$OUT/adb-verbinden.txt" | tr -d '\r'))"
else fail "Termux bekommt keine ADB-Verbindung: $(tr '\n' ' ' < "$OUT/adb-verbinden.txt" | cut -c1-300)"; fi
shot 1-termux-adb
A shell input keyevent 3

# rish from the Shizuku APK on the phone, authorized in Shizuku (DroidSetup SetupRish).
A shell "sh -c 'd=\$(dirname \$(pm path moe.shizuku.privileged.api | head -n1 | cut -d: -f2)); for f in \$d/lib/*/libshizuku.so; do if [ -x \$f ]; then \$f; exit \$?; fi; done'" > "$OUT/shizuku-start.txt" 2>&1
sleep 3
if A shell pidof shizuku_server > /dev/null 2>&1; then ok "Shizuku läuft (per ADB gestartet)"; else fail "Shizuku startet nicht (siehe shizuku-start.txt)"; fi
path=$(A shell pm path moe.shizuku.privileged.api | tr -d '\r' | grep base.apk | head -n1 | sed 's/^package://')
A pull "$path" shizuku-base.apk > /dev/null 2>&1
unzip -p shizuku-base.apk assets/rish | sed 's/RISH_APPLICATION_ID="PKG"/RISH_APPLICATION_ID="com.termux"/' > rish
unzip -p shizuku-base.apk assets/rish_shizuku.dex > rish_shizuku.dex
push rish rish 700
push rish_shizuku.dex rish_shizuku.dex 400
tapped=""
app_start rish-test "timeout 45 $TH/rish -c id < /dev/null"
app_wait rish-test 60 '[ -z "$tapped" ] && { dump; if grep -q moe.shizuku.privileged.api "$OUT/ui.xml"; then shot 2-shizuku-frage; xy=$(centre "Allow all the time|Immer zulassen|Immer erlauben|Allow|Zulassen") && { A shell input tap $xy; tapped=1; }; fi; }' > "$OUT/rish-test.txt"
if ! grep -qE 'uid=(2000|0)\(' "$OUT/rish-test.txt" && [ -n "$tapped" ]; then
  log "erster rish-Aufruf nach der Freigabe: $(tr '\n' ' ' < "$OUT/rish-test.txt" | cut -c1-100) – zweiter Aufruf"
  app_start rish-test "timeout 30 $TH/rish -c id < /dev/null"
  app_wait rish-test 45 > "$OUT/rish-test.txt"
fi
if grep -qE 'uid=(2000|0)\(' "$OUT/rish-test.txt"; then ok "Termux darf Shizuku nutzen (rish${tapped:+, Freigabe angetippt})"
else fail "rish geht nicht: $(tr '\n' ' ' < "$OUT/rish-test.txt" | cut -c1-300)"; fi
A shell input keyevent 3

# The guard needs rish while Termux is in the background (after a reboot nobody opens it): start, then Home.
app_start rish-hinten "sleep 15
timeout 30 $TH/rish -c id < /dev/null"
A shell input keyevent 3
app_wait rish-hinten 70 > "$OUT/rish-hinten.txt"
if grep -qE 'uid=(2000|0)\(' "$OUT/rish-hinten.txt"; then ok "rish geht auch mit Termux im Hintergrund"
else fail "rish im Hintergrund: $(tr '\n' ' ' < "$OUT/rish-hinten.txt" | cut -c1-300)"; fi

# Scripts into Termux, then start the guard by typing into Termux (DroidSetup StartGuard).
push DroidSetup/termux/duo-guard.sh duo-guard.sh 700
push DroidSetup/termux/start-duo-guard .termux/boot/start-duo-guard 700
if T "test -x ~/duo-guard.sh && test -x ~/.termux/boot/start-duo-guard && head -n1 ~/duo-guard.sh" | grep -q '^#!'; then ok "Skripte in Termux angelegt"
else fail "Skripte fehlen in Termux"; fi
A shell settings put secure enabled_accessibility_services com.example/.Other
A shell settings put system fold_lock_behavior_setting sleep_on_fold_key
since=$(now)
A shell input keyevent 224
A shell am start -n com.termux/.app.TermuxActivity > /dev/null 2>&1
sleep 2
A shell input text "$TH/.termux/boot/start-duo-guard"
A shell input keyevent 66
if started_since "$since" 10; then ok "Wächter läuft (in Termux eingetippt)"
else
  fail "Wächter startet nicht durch Eintippen"
  T "$TH/.termux/boot/start-duo-guard" > /dev/null 2>&1
  started_since "$since" 8 && log "über run-as gestartet"
fi
shot 3-termux-waechter
A shell input keyevent 3

# The first round repairs what was changed above.
fixed=""
for i in $(seq 1 30); do
  sleep 1
  case ":$(setting secure enabled_accessibility_services):" in *":$DUO_A11Y:"*) [ "$(setting system fold_lock_behavior_setting)" = stay_awake_on_fold_key ] && { fixed=1; break; } ;; esac
done
[ -n "$fixed" ] && ok "Wächter hat Bedienungshilfe und Zuklappen-Einstellung repariert" \
  || fail "Wächter hat nichts repariert: $(setting secure enabled_accessibility_services) / $(setting system fold_lock_behavior_setting)"
[ "$(setting secure enabled_accessibility_services)" = "com.example/.Other:$DUO_A11Y" ] && ok "andere Bedienungshilfen bleiben an" || fail "Liste der Bedienungshilfen: $(setting secure enabled_accessibility_services)"
T "cat ~/duo-guard.log" > "$OUT/duo-guard-1.log" 2>&1
grep -q "verbunden über ADB" "$OUT/duo-guard-1.log" && ok "Log: verbunden über ADB" || fail "Log ohne ADB-Verbindung"

# Next round a minute later: Duo's service switched off again.
A shell settings put secure enabled_accessibility_services com.example/.Other
again=""
for i in $(seq 1 80); do sleep 1; case ":$(setting secure enabled_accessibility_services):" in *":$DUO_A11Y:"*) again=1; break ;; esac; done
[ -n "$again" ] && ok "nach $i s wieder eingeschaltet (prüft jede Minute)" || fail "zweite Runde hat die Bedienungshilfe nicht eingeschaltet"

# Without ADB (as after a reboot) over Shizuku: pause the running guard, one round with a closed port, inside the
# app but with Termux in the background (after a reboot nobody opens it).
T "touch ~/.duo-guard-off" > /dev/null
A shell settings put system fold_lock_behavior_setting sleep_on_fold_key
app_start rish-runde "sleep 15
DUO_GUARD_ONCE=1 DUO_GUARD_DEVICE=127.0.0.1:5999 DUO_GUARD_LOG=$TH/rish-test.log DUO_GUARD_OFF=$TH/nicht-da DUO_GUARD_ALIVE=$TH/rish-test.alive $TH/duo-guard.sh"
A shell input keyevent 3
app_wait rish-runde 100 > "$OUT/rish-runde.txt"
if grep -q "über Shizuku" "$OUT/rish-runde.txt" && [ "$(setting system fold_lock_behavior_setting)" = stay_awake_on_fold_key ]; then ok "ohne ADB, Termux im Hintergrund: repariert über Shizuku (rish)"
else fail "ohne ADB über Shizuku: $(tr '\n' ' ' < "$OUT/rish-runde.txt" | cut -c1-300)"; fi
T "rm -f ~/.duo-guard-off" > /dev/null

# A second start (e.g. step 7 again) replaces the running guard instead of adding one.
old=$(T "cat ~/.duo-guard.pid" | tr -dc 0-9)
T "DUO_GUARD_INTERVAL=5 nohup ~/duo-guard.sh > /dev/null 2>&1 &" > /dev/null
sleep 75
T "cat ~/duo-guard.log" > "$OUT/duo-guard-2.log" 2>&1
grep -q "abgelöst.*$old" "$OUT/duo-guard-2.log" && ok "zweiter Start löst den laufenden Wächter ab (PID $old)" || fail "alter Wächter (PID $old) läuft weiter"

# Reboot: Termux:Boot starts the guard again (its first sign of life comes after the reboot).
before_reboot=$(now)
TT=60 A reboot
sleep 15
TT=300 A wait-for-device
for i in $(seq 1 90); do [ "$(A shell getprop sys.boot_completed | tr -d '\r')" = 1 ] && break; sleep 2; done
A shell input keyevent 82 > /dev/null 2>&1
if started_since "$((before_reboot + 1))" 180; then
  ok "nach dem Neustart von Termux:Boot gestartet ($(T "tail -n 30 ~/duo-guard.log" | grep gestartet | tail -n1 | tr -d '\r'))"
else fail "nach dem Neustart läuft kein Wächter (Termux:Boot)"; fi
sleep 5
shot 4-nach-neustart
T "tail -n 4 ~/duo-guard.log" >> "$OUT/status.txt" 2>&1
finish

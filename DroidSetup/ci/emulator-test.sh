#!/usr/bin/env bash
# Runs inside the Android emulator job: does on the phone what DroidSetup's step 7 (Duo-Wächter) does, with the same
# adb commands as DroidSetup.exe, and checks the result: Termux + Termux:Boot, adb + tmux in Termux, rish from the
# Shizuku APK authorized in Shizuku, the scripts copied into Termux, the guard started from Termux's terminal,
# repairing settings over ADB and over Shizuku, and starting again after a reboot through Termux:Boot.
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
# DroidSetup's TermuxRun: a bash command as the Termux app (no quotes inside).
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
guard_running() { T "kill -0 \$(cat ~/.duo-guard.pid 2>/dev/null) 2>/dev/null && echo LAEUFT" 2>/dev/null | grep -q LAEUFT; }
setting() { A shell settings get "$1" "$2" | tr -d '\r'; }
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
sleep 3

# --- step 7
TT=900 T "command -v adb || (apt-get update -q && apt-get install -y -q -o Dpkg::Options::=--force-confnew android-tools)" > "$OUT/apt.txt" 2>&1
TT=900 T "command -v tmux || (apt-get update -q && apt-get install -y -q -o Dpkg::Options::=--force-confnew tmux)" >> "$OUT/apt.txt" 2>&1
if T "command -v adb && command -v tmux" > /dev/null 2>&1; then ok "adb und tmux in Termux installiert"; else fail "adb/tmux in Termux (siehe apt.txt)"; finish; fi
A shell monkey -p com.termux.boot -c android.intent.category.LAUNCHER 1 > /dev/null 2>&1
sleep 3
A shell input keyevent 3
for p in com.termux com.termux.boot org.duofold.live; do A shell dumpsys deviceidle whitelist +$p > /dev/null 2>&1; done
A shell settings put system fold_lock_behavior_setting stay_awake_on_fold_key

# Termux's adb on the phone itself (DroidSetup TermuxAdb: first try, then tcpip 5555, then the prompt).
log "ro.adb.secure=$(A shell getprop ro.adb.secure | tr -d '\r') service.adb.tcp.port=$(A shell getprop service.adb.tcp.port | tr -d '\r')"
T "adb start-server > /dev/null 2>&1" > /dev/null
connected() { T "adb connect 127.0.0.1:5555 > /dev/null 2>&1; adb devices" 2>/dev/null | grep -qE '^127\.0\.0\.1:5555[[:space:]]+device'; }
adb_ok=""
for i in $(seq 1 20); do
  if connected; then adb_ok=1; break; fi
  [ "$i" = 4 ] && { A tcpip 5555 > /dev/null 2>&1; sleep 3; TT=60 A wait-for-device; }
  dump
  # "Allow USB debugging?": what the user confirms on the phone.
  if xy=$(centre 'Always allow from this computer|Immer von diesem Computer zulassen'); then A shell input tap $xy; sleep 1; fi
  if xy=$(centre 'Allow|ALLOW|Zulassen'); then A shell input tap $xy; fi
  sleep 3
done
[ -n "$adb_ok" ] && ok "Termux ist mit ADB verbunden (127.0.0.1:5555)" || fail "Termux bekommt keine ADB-Verbindung"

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
(T "timeout 40 ~/rish -c id" > "$OUT/rish-first.txt" 2>&1 &)
tapped=""
for i in $(seq 1 30); do
  sleep 1
  dump
  grep -q 'moe.shizuku.privileged.api' "$OUT/ui.xml" || continue
  shot 1-shizuku-frage
  if xy=$(centre 'Allow all the time|Immer zulassen|Immer erlauben|Allow|Zulassen'); then A shell input tap $xy; tapped=1; break; fi
done
sleep 5
if T "timeout 25 ~/rish -c id" 2>/dev/null | grep -qE 'uid=(2000|0)\('; then ok "Termux darf Shizuku nutzen (rish${tapped:+, Freigabe angetippt})"
else fail "rish geht nicht ($(tr '\n' ' ' < "$OUT/rish-first.txt" | cut -c1-200))"; fi

# Scripts into Termux, then start the guard by typing into Termux (DroidSetup StartGuard).
push DroidSetup/termux/duo-guard.sh duo-guard.sh 700
push DroidSetup/termux/start-duo-guard .termux/boot/start-duo-guard 700
if T "test -x ~/duo-guard.sh && test -x ~/.termux/boot/start-duo-guard && head -n1 ~/duo-guard.sh" | grep -q '^#!'; then ok "Skripte in Termux angelegt"
else fail "Skripte fehlen in Termux"; fi
A shell settings put secure enabled_accessibility_services com.example/.Other
A shell settings put system fold_lock_behavior_setting sleep_on_fold_key
T "kill \$(cat ~/.duo-guard.pid 2>/dev/null) 2>/dev/null; tmux kill-session -t duo-guard 2>/dev/null; true" > /dev/null
A shell input keyevent 224
A shell am start -n com.termux/.app.TermuxActivity > /dev/null
sleep 3
A shell input text '~/.termux/boot/start-duo-guard'
A shell input keyevent 66
started=""
for i in $(seq 1 10); do sleep 1; if guard_running; then started=typed; break; fi; done
shot 2-termux-waechter
if [ -z "$started" ]; then
  log "Eintippen hat nicht geklappt – Start über run-as"
  T "~/.termux/boot/start-duo-guard" > /dev/null 2>&1
  for i in $(seq 1 8); do sleep 1; if guard_running; then started=run-as; break; fi; done
fi
[ -n "$started" ] && ok "Wächter läuft (gestartet: $started)" || fail "Wächter startet nicht"
A shell input keyevent 3

# The first round repairs what was changed above.
fixed=""
for i in $(seq 1 30); do
  sleep 1
  case ":$(setting secure enabled_accessibility_services):" in *":$DUO_A11Y:"*) [ "$(setting system fold_lock_behavior_setting)" = stay_awake_on_fold_key ] && { fixed=1; break; } ;; esac
done
[ -n "$fixed" ] && ok "Wächter hat Bedienungshilfe und Zuklappen-Einstellung repariert (über ADB)" \
  || fail "Wächter hat nichts repariert: $(setting secure enabled_accessibility_services) / $(setting system fold_lock_behavior_setting)"
[ "$(setting secure enabled_accessibility_services)" = "com.example/.Other:$DUO_A11Y" ] && ok "andere Bedienungshilfen bleiben an" || fail "Liste der Bedienungshilfen: $(setting secure enabled_accessibility_services)"
T "cat ~/duo-guard.log" > "$OUT/duo-guard-1.log" 2>&1
grep -q "verbunden über ADB" "$OUT/duo-guard-1.log" && ok "Log: verbunden über ADB" || fail "Log ohne ADB-Verbindung"

# Next round a minute later: Duo's service switched off again.
A shell settings put secure enabled_accessibility_services com.example/.Other
again=""
for i in $(seq 1 80); do sleep 1; case ":$(setting secure enabled_accessibility_services):" in *":$DUO_A11Y:"*) again=1; break ;; esac; done
[ -n "$again" ] && ok "nach $i s wieder eingeschaltet (prüft jede Minute)" || fail "zweite Runde hat die Bedienungshilfe nicht eingeschaltet"

# Without ADB (as after a reboot) over Shizuku: pause the running guard, one round with a closed port.
T "touch ~/.duo-guard-off" > /dev/null
A shell settings put system fold_lock_behavior_setting sleep_on_fold_key
T "DUO_GUARD_ONCE=1 DUO_GUARD_DEVICE=127.0.0.1:5999 DUO_GUARD_LOG=~/rish-test.log DUO_GUARD_OFF=~/nicht-da ~/duo-guard.sh" > "$OUT/rish-round.txt" 2>&1
if grep -q "über Shizuku" "$OUT/rish-round.txt" && [ "$(setting system fold_lock_behavior_setting)" = stay_awake_on_fold_key ]; then ok "ohne ADB: repariert über Shizuku (rish)"
else fail "ohne ADB über Shizuku: $(tr '\n' ' ' < "$OUT/rish-round.txt" | cut -c1-300)"; fi
T "rm -f ~/.duo-guard-off" > /dev/null

# Reboot: Termux:Boot starts the guard again.
before=$(T "cat ~/.duo-guard.pid")
TT=60 A reboot
sleep 15
TT=300 A wait-for-device
for i in $(seq 1 90); do [ "$(A shell getprop sys.boot_completed | tr -d '\r')" = 1 ] && break; sleep 2; done
A shell input keyevent 82 > /dev/null 2>&1
back=""
for i in $(seq 1 60); do sleep 3; if guard_running; then back=1; break; fi; done
after=$(T "cat ~/.duo-guard.pid" 2>/dev/null)
if [ -n "$back" ] && [ "$after" != "$before" ]; then ok "nach dem Neustart von Termux:Boot gestartet (PID $before → $after)"
else fail "nach dem Neustart läuft kein Wächter (Termux:Boot)"; fi
sleep 5
shot 3-nach-neustart
T "tail -n 4 ~/duo-guard.log" >> "$OUT/status.txt" 2>&1
finish

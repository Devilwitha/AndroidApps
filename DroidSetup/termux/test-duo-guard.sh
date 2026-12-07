#!/usr/bin/env bash
# Tests duo-guard.sh without a phone: a fake adb (and rish) plays the phone with its settings in files.
# Run: bash DroidSetup/termux/test-duo-guard.sh   (CI runs it before building DroidSetup.exe)
set -u
HERE=$(cd "$(dirname "$0")" && pwd)
GUARD="$HERE/duo-guard.sh"
T=$(mktemp -d)
trap 'rm -rf "$T"' EXIT
fails=0
A11Y=org.duofold.live/org.duofold.live.StandaloneService

# The phone: answers the shell commands the guard sends; state lives in $T/phone.
cat > "$T/phone.sh" <<'EOF'
#!/usr/bin/env bash
P="$PHONE"
cmd="$1"
echo "$cmd" >> "$P/commands"
case "$cmd" in
  "pidof shizuku_server") cat "$P/shizuku" 2>/dev/null ;;
  "settings get secure enabled_accessibility_services") cat "$P/a11y" 2>/dev/null || echo null ;;
  "settings put secure enabled_accessibility_services "*) echo "${cmd#settings put secure enabled_accessibility_services }" > "$P/a11y"; echo "${cmd#settings put secure enabled_accessibility_services }" >> "$P/a11y-history" ;;
  "settings delete secure enabled_accessibility_services") rm -f "$P/a11y"; echo "(leer)" >> "$P/a11y-history" ;;
  "settings put secure accessibility_enabled 1") ;;
  "dumpsys accessibility") [ -f "$P/crashed" ] && echo "     Crashed services:{ComponentInfo{org.duofold.live/org.duofold.live.StandaloneService}}" || echo "     Crashed services:{}" ;;
  "settings get system fold_lock_behavior_setting") cat "$P/fold" 2>/dev/null || echo null ;;
  "settings put system fold_lock_behavior_setting "*) echo "${cmd##* }" > "$P/fold" ;;
  "cmd deviceidle whitelist") cat "$P/whitelist" 2>/dev/null ;;
  "cmd deviceidle whitelist +"*) echo "user,${cmd##*+},10234" >> "$P/whitelist" ;;
  "dumpsys activity activities"*) [ -f "$P/pip" ] && echo "    mode=pinned" ;;
  "appops set "*) ;;
  d=*libshizuku.so*) echo 4242 > "$P/shizuku" ;;
  "id -u") echo 2000 ;;
  *) echo "unbekannt: $cmd" >> "$P/unknown" ;;
esac
EOF
cat > "$T/adb" <<'EOF'
#!/usr/bin/env bash
[ "$1" = connect ] && { echo "connected to $2"; exit 0; }
[ "$1" = -s ] && shift 2
case "$1" in
  get-state) if [ -f "$PHONE/offline" ]; then echo "error: device offline" >&2; exit 1; fi; echo device ;;
  shell) shift; bash "$PHONE_SH" "$*" ;;
esac
EOF
cat > "$T/rish" <<'EOF'
#!/usr/bin/env bash
[ -f "$PHONE/no-shizuku" ] && { echo "Shizuku is not running" >&2; exit 1; }
[ "$1" = -c ] && bash "$PHONE_SH" "$2"
EOF
chmod +x "$T/phone.sh" "$T/adb" "$T/rish"

# One run of the guard against a fresh phone; $1 = name, then shell code that prepares the phone.
run() {
  name=$1
  export PHONE="$T/$name" PHONE_SH="$T/phone.sh"
  rm -rf "$PHONE"; mkdir -p "$PHONE"
  eval "$2"
  DUO_GUARD_ONCE=1 DUO_GUARD_ADB="$T/adb" DUO_GUARD_RISH="${RISH_FOR_TEST:-$T/none}" DUO_GUARD_LOG="$PHONE/log" \
    DUO_GUARD_OFF="$PHONE/off" HOME="$PHONE" bash "$GUARD" > /dev/null 2>&1
}
expect() { # $1 description, $2 test command
  if eval "$2"; then echo "ok   $name: $1"; else echo "FAIL $name: $1"; fails=$((fails + 1)); echo "     log: $(tr '\n' '|' < "$PHONE/log" 2>/dev/null)"; fi
}

run broken 'echo other/svc > "$PHONE/a11y"'
expect "Shizuku neu gestartet" '[ "$(cat "$PHONE/shizuku")" = 4242 ] && grep -q "Shizuku läuft wieder" "$PHONE/log"'
expect "Bedienungshilfe eingeschaltet, andere bleiben" '[ "$(cat "$PHONE/a11y")" = "other/svc:$A11Y" ]'
expect "Eingeschränkte Einstellungen freigegeben" 'grep -q "appops set org.duofold.live ACCESS_RESTRICTED_SETTINGS allow" "$PHONE/commands"'
expect "Zuklappen: wach bleiben" '[ "$(cat "$PHONE/fold")" = stay_awake_on_fold_key ]'
expect "Akku-Ausnahme" 'grep -q org.duofold.live "$PHONE/whitelist"'
expect "keine unbekannten Befehle" '[ ! -f "$PHONE/unknown" ]'

run empty-a11y 'echo 1 > "$PHONE/shizuku"'
expect "Bedienungshilfe ohne andere Dienste" '[ "$(cat "$PHONE/a11y")" = "$A11Y" ]'

run crashed 'echo 1 > "$PHONE/shizuku"; echo "other/svc:$A11Y" > "$PHONE/a11y"; touch "$PHONE/crashed"'
expect "abgestürzt: aus und wieder ein" '[ "$(sed -n 1p "$PHONE/a11y-history")" = other/svc ] && [ "$(sed -n 2p "$PHONE/a11y-history")" = "other/svc:$A11Y" ]'
expect "Absturz im Log" 'grep -q "abgestürzt" "$PHONE/log"'

run all-good 'echo 1 > "$PHONE/shizuku"; echo "$A11Y" > "$PHONE/a11y"; echo stay_awake_on_fold_key > "$PHONE/fold"; echo "user,org.duofold.live,10234" > "$PHONE/whitelist"'
expect "nichts geändert" '[ ! -f "$PHONE/a11y-history" ] && ! grep -q "settings put" "$PHONE/commands"'
expect "nur Start und Verbindung im Log" '[ "$(wc -l < "$PHONE/log")" -eq 2 ]'

run pip 'echo 1 > "$PHONE/shizuku"; echo "$A11Y" > "$PHONE/a11y"; touch "$PHONE/pip"'
expect "Bild-im-Bild-Hinweis" 'grep -q "Bild-im-Bild" "$PHONE/log"'

run offline 'touch "$PHONE/offline" "$PHONE/no-shizuku"'
expect "ohne ADB und Shizuku: wartet" 'grep -q "keine ADB-Verbindung" "$PHONE/log" && [ ! -f "$PHONE/a11y" ]'

RISH_FOR_TEST="$T/rish" run after-reboot 'touch "$PHONE/offline"; echo 1 > "$PHONE/shizuku"'
expect "nach Neustart über Shizuku (rish)" 'grep -q "über Shizuku" "$PHONE/log" && [ "$(cat "$PHONE/a11y")" = "$A11Y" ]'

run paused 'touch "$PHONE/off"'
expect "pausiert" 'grep -q "pausiert" "$PHONE/log" && [ ! -f "$PHONE/commands" ]'
expect "Lebenszeichen für DroidSetup" '[ $(( $(date +%s) - $(cat "$PHONE/.duo-guard.alive") )) -lt 30 ]'

# A newer guard takes over: the running one notices it in its next round and ends.
name=takeover
export PHONE="$T/takeover" PHONE_SH="$T/phone.sh"
mkdir -p "$PHONE"; touch "$PHONE/off"
DUO_GUARD_INTERVAL=1 DUO_GUARD_ADB="$T/adb" DUO_GUARD_RISH="$T/none" DUO_GUARD_LOG="$PHONE/log" DUO_GUARD_OFF="$PHONE/off" \
  HOME="$PHONE" bash "$GUARD" > /dev/null 2>&1 &
guard=$!
sleep 2
expect "trägt sich ein" '[ "$(cat "$PHONE/.duo-guard.pid")" = "$guard" ]'
echo 999999 > "$PHONE/.duo-guard.pid"
for i in 1 2 3 4 5 6; do kill -0 $guard 2>/dev/null || break; sleep 1; done
expect "älterer Wächter beendet sich" '! kill -0 $guard 2>/dev/null && grep -q "abgelöst" "$PHONE/log"'
kill $guard 2>/dev/null

if [ "$fails" -gt 0 ]; then echo "$fails Test(s) fehlgeschlagen"; exit 1; fi
echo "Duo-Wächter: alle Tests OK"

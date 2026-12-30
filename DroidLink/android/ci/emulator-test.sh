#!/usr/bin/env bash
# Runs inside the Android emulator job: installs the release APK, sets it up like DroidLink.exe does ("App
# einrichten": accessibility service, screen capture without asking), starts the transmission and acts as the
# PC with a small Python client over adb forward: receives frames, taps the app's test field, presses Home,
# stops the transmission from the PC, starts it again in the app and stops it with the app's stop button.
set -u
OUT="$GITHUB_WORKSPACE/ci-out-link"
FAILED="$GITHUB_WORKSPACE/link-failed"
PKG=com.bollshii.droidlink
APK="$GITHUB_WORKSPACE/Build/DroidLink.apk"
mkdir -p "$OUT"
exec < /dev/null
log() { echo "$*" | tee -a "$OUT/status.txt"; }
fail() { log "FEHLER: $*"; touch "$FAILED"; }
A() { timeout -k 5 "${TT:-60}" adb "$@"; }
shot() { A shell screencap -p /sdcard/ci.png > /dev/null 2>&1 && A pull /sdcard/ci.png "$OUT/$1.png" > /dev/null 2>&1; }
dump() { A shell uiautomator dump /sdcard/ui.xml > /dev/null 2>&1 && A pull /sdcard/ui.xml "$OUT/ui.xml" > /dev/null 2>&1; }
# Centre of the element whose text contains $1 ("x y"), from the last dump.
centre() {
  local b
  b=$(grep -o "text=\"[^\"]*$1[^\"]*\"[^>]*bounds=\"\[[0-9]*,[0-9]*\]\[[0-9]*,[0-9]*\]\"" "$OUT/ui.xml" | head -n1 | grep -o 'bounds="[^"]*"' | grep -o '[0-9]\+')
  [ -n "$b" ] || return 1
  set -- $b
  echo "$(( ($1 + $3) / 2 )) $(( ($2 + $4) / 2 ))"
}

A shell settings put global hide_error_dialogs 1 || true
if ! TT=300 A install -r "$APK" > "$OUT/install.log" 2>&1; then fail "Installation"; exit 0; fi
# What DroidLink.exe "App aufs Handy + einrichten" does:
A shell pm grant $PKG android.permission.WRITE_SECURE_SETTINGS
A shell pm grant $PKG android.permission.POST_NOTIFICATIONS
A shell appops set $PKG PROJECT_MEDIA allow
A shell settings put secure enabled_accessibility_services $PKG/$PKG.ControlService
A shell settings put secure accessibility_enabled 1
A logcat -c || true

A shell am start -W -n "$PKG/.MainActivity" --ez start_stream true > /dev/null
sleep 6
dump
# If Android still asks for the screen capture: confirm it.
if ! grep -q 'PIN' "$OUT/ui.xml"; then
  for t in "Start now" "Jetzt starten" "Start" "Starten"; do
    if xy=$(centre "$t"); then A shell input tap $xy; sleep 4; break; fi
  done
  dump
fi
shot 1-app
SCREEN=$(A shell wm size | grep -o '[0-9]*x[0-9]*' | tail -n1)
W=${SCREEN%x*}; H=${SCREEN#*x}
if grep -q 'PIN' "$OUT/ui.xml"; then log "OK: Übertragung läuft (PIN angezeigt)"; else fail "Übertragung startet nicht"; fi
xy=$(centre "Vom PC aus hier tippen") || { A shell input swipe $((W/2)) $((H*3/4)) $((W/2)) $((H/3)) 300; sleep 2; dump; xy=$(centre "Vom PC aus hier tippen"); }
log "Testfeld bei: ${xy:-nicht gefunden} (Bildschirm ${W}x${H})"

A forward tcp:50505 tcp:50505
python3 - "$OUT" "$W" "$H" "${xy:-}" <<'PY' > "$OUT/client.txt" 2>&1
import socket, struct, sys, time
out, W, H, xy = sys.argv[1], int(sys.argv[2]), int(sys.argv[3]), sys.argv[4]
s = socket.create_connection(("127.0.0.1", 50505), timeout=15)
s.sendall(b"DROIDLINK 1 \n")  # over adb forward the app needs no PIN
f = s.makefile("rb")
line = f.readline().decode().strip()
print("Antwort:", line)
assert line.startswith("OK "), line
def frame():
    head = f.read(5)
    t, n = head[0], struct.unpack(">I", head[1:])[0]
    data = f.read(n)
    assert t == 1 and data[:2] == b"\xff\xd8", "kein JPEG"
    return data
start = time.time()
first = frame()
open(out + "/frame-1.jpg", "wb").write(first)
count = 1
while time.time() - start < 6:
    frame(); count += 1
print("BILDER", count, "in", round(time.time() - start, 1), "s, erstes", len(first), "Bytes")
if xy:
    x, y = map(int, xy.split())
    nx, ny = round(x / (W - 1) * 65535), round(y / (H - 1) * 65535)
    s.sendall(struct.pack(">BBHH", 1, 0, nx, ny))
    time.sleep(0.08)
    s.sendall(struct.pack(">BBHH", 1, 1, nx, ny))
    print("TIPPEN gesendet", nx, ny)
time.sleep(2)
last = frame()
open(out + "/frame-2.jpg", "wb").write(last)
print("OK")
s.close()
PY
cat "$OUT/client.txt" >> "$OUT/status.txt"
if grep -q '^OK' "$OUT/client.txt"; then log "OK: Bilder empfangen ($(grep -o 'BILDER [0-9]*' "$OUT/client.txt"))"; else fail "Client: $(tail -n 2 "$OUT/client.txt")"; fi
sleep 1
dump
if grep -q 'tippen: 1×' "$OUT/ui.xml"; then log "OK: Antippen vom PC ist angekommen (Bedienungshilfe)"; else fail "Antippen vom PC kam nicht an"; fi
shot 2-nach-tippen

# Home over the protocol, then the launcher must be in front.
python3 - <<'PY' >> "$OUT/client.txt" 2>&1
import socket, time
s = socket.create_connection(("127.0.0.1", 50505), timeout=15)
s.sendall(b"DROIDLINK 1 \n")
f = s.makefile("rb"); f.readline()
s.sendall(bytes([6, 2]))
time.sleep(2)
s.close()
PY
sleep 2
focus=$(A shell dumpsys window | grep -m1 mCurrentFocus)
log "Fokus nach Home: $focus"
if echo "$focus" | grep -q "$PKG"; then fail "Home kam nicht an"; else log "OK: Home vom PC ist angekommen"; fi
shot 3-home

# Stop from the PC (DroidLink.exe "Übertragung stoppen" sends C_STOP = 9): the phone hangs up and ends the transmission.
stream_running() { A shell dumpsys activity services "$PKG" | grep -q 'StreamService'; }
python3 - <<'PY' > "$OUT/stop.txt" 2>&1
import socket, time
s = socket.create_connection(("127.0.0.1", 50505), timeout=15)
s.sendall(b"DROIDLINK 1 \n")
f = s.makefile("rb")
print("Antwort:", f.readline().decode().strip())
s.sendall(bytes([9]))
s.settimeout(10)
start = time.time()
try:
    while s.recv(65536):  # frames may still arrive until the phone hangs up
        pass
    print("STOPP: Handy hat nach", round(time.time() - start, 1), "s aufgelegt")
except Exception as e:
    print("STOPP: Handy hat nicht aufgelegt:", e)
s.close()
PY
cat "$OUT/stop.txt" >> "$OUT/status.txt"
sleep 2
if grep -q ' s aufgelegt' "$OUT/stop.txt" && ! stream_running; then
  log "OK: Stopp vom PC beendet die Übertragung"
else
  fail "Stopp vom PC: $(tail -n1 "$OUT/stop.txt"), Dienst läuft noch: $(stream_running && echo ja || echo nein)"
fi
A shell am start -W -n "$PKG/.MainActivity" > /dev/null
sleep 3
dump
shot 4-vom-pc-gestoppt
if grep -q 'PC aus gestoppt' "$OUT/ui.xml" && grep -q 'bertragung starten' "$OUT/ui.xml"; then log "OK: App zeigt „vom PC aus gestoppt“"; else fail "App zeigt den Stopp vom PC nicht an"; fi

# Start again in the app, then the red stop button on the phone.
if xy=$(centre "bertragung starten"); then A shell input tap $xy; sleep 5; dump; fi
if ! grep -q 'PIN' "$OUT/ui.xml"; then
  for t in "Start now" "Jetzt starten" "Start" "Starten"; do
    if xy=$(centre "$t"); then A shell input tap $xy; sleep 4; break; fi
  done
  dump
fi
shot 5-wieder-gestartet
if grep -q 'PIN' "$OUT/ui.xml" && stream_running; then
  log "OK: Übertragung in der App wieder gestartet"
  if xy=$(centre "bertragung stoppen"); then
    A shell input tap $xy
    sleep 3
    dump
    if ! stream_running && grep -q 'bertragung starten' "$OUT/ui.xml"; then log "OK: Stopp-Knopf in der App beendet die Übertragung"; else fail "Stopp-Knopf in der App wirkt nicht"; fi
  else
    fail "Stopp-Knopf in der App nicht gefunden"
  fi
else
  fail "Übertragung startet in der App nicht wieder"
fi
shot 6-in-der-app-gestoppt

# ---------------------------------------------------------------- remote access ("Fernzugriff")
# A stand-in for DroidLink.exe --hub (ci/hub-standin.py) runs on the CI machine, 10.0.2.2 from inside the emulator.
# The emulator's adbd already listens on 127.0.0.1:5555 (like a phone after "adb tcpip 5555"); if not, "adb reverse"
# puts it there. Real adb then runs through the whole tunnel (hub → app → adbd).
log "--- Fernzugriff ---"
# Centre of the element whose text is exactly $1.
centre_exact() {
  local b
  b=$(grep -o "text=\"$1\"[^>]*bounds=\"\[[0-9]*,[0-9]*\]\[[0-9]*,[0-9]*\]\"" "$OUT/ui.xml" | head -n1 | grep -o 'bounds="[^"]*"' | grep -o '[0-9]\+')
  [ -n "$b" ] || return 1
  set -- $b
  echo "$(( ($1 + $3) / 2 )) $(( ($2 + $4) / 2 ))"
}
# Scrolls to the top, then down until a text is on screen (dump in ui.xml).
seek() {
  for i in 1 2 3 4 5 6 7 8; do A shell input swipe $((W/2)) $((H/4)) $((W/2)) $((H*3/4)) 150; done
  sleep 1
  for i in 1 2 3 4 5 6 7 8 9 10; do
    dump
    grep -q "$1" "$OUT/ui.xml" && return 0
    A shell input swipe $((W/2)) $((H*3/4)) $((W/2)) $((H/4)) 300
    sleep 1
  done
  return 1
}
openssl req -x509 -newkey rsa:2048 -nodes -keyout "$OUT/hub-key.pem" -out "$OUT/hub-cert.pem" -days 2 -subj "/CN=DroidLink Test" > /dev/null 2>&1
rm -f "$OUT/approve" "$OUT/ask" "$OUT/hub-code.txt" "$OUT/hub-answer.txt"
python3 "$GITHUB_WORKSPACE/DroidLink/android/ci/hub-standin.py" "$OUT" > "$OUT/hub-stdout.txt" 2>&1 &
HUB_PID=$!
sleep 1
if A shell "cat /proc/net/tcp /proc/net/tcp6" | grep -qi ':15B3 [0-9A-F:]* 0A'; then
  log "adbd im Emulator lauscht schon auf Port 5555"
else
  A reverse tcp:5555 tcp:5555 > /dev/null 2>&1 && log "Port 5555 im Emulator per adb reverse" || log "HINWEIS: Port 5555 im Emulator nicht verfügbar"
fi
A shell am start -W -n "$PKG/.MainActivity" --es remote_server 10.0.2.2:47800 --ez remote_enable true > /dev/null
for i in $(seq 1 40); do [ -s "$OUT/hub-code.txt" ] && break; sleep 1; done
CODE=$(cat "$OUT/hub-code.txt" 2>/dev/null)
if [ -n "$CODE" ]; then log "OK: App meldet sich beim Server, Code $CODE"; else fail "App meldet sich nicht beim Server: $(tail -n3 "$OUT/hub.log" 2>/dev/null)"; fi
if [ -n "$CODE" ] && seek "$CODE"; then log "OK: App zeigt denselben Freigabe-Code"; else fail "App zeigt den Code ${CODE:-?} nicht"; fi
shot 7-fernzugriff-code
touch "$OUT/approve"
for i in $(seq 1 20); do grep -q ONLINE "$OUT/hub.log" 2>/dev/null && break; sleep 1; done
sleep 2
if seek "Verbunden mit 10.0.2.2"; then log "OK: App zeigt „Verbunden“ nach der Freigabe (Schalter und Adresse vom Intent übernommen)"; else fail "App zeigt die Verbindung nicht"; fi
if seek 'ADB über TCP ist an'; then log "OK: App sieht ADB über TCP (Port 5555)"; else fail "App sieht Port 5555 nicht"; fi
shot 8-fernzugriff-verbunden

R=127.0.0.1:47811
A connect $R > "$OUT/remote-connect.txt" 2>&1
sleep 3
MODEL=$(TT=40 A -s $R shell getprop ro.product.model 2>&1 | tr -d '\r')
REAL=$(A shell getprop ro.product.model | tr -d '\r')
if [ -n "$REAL" ] && [ "$MODEL" = "$REAL" ]; then log "OK: adb über den Fernzugriff ($R): $MODEL"; else fail "adb über den Fernzugriff: '$MODEL' statt '$REAL' ($(cat "$OUT/remote-connect.txt"))"; fi
if TT=300 A -s $R install -r -g "$GITHUB_WORKSPACE/Build/DroidPlay.apk" > "$OUT/remote-install.txt" 2>&1 && grep -q Success "$OUT/remote-install.txt"; then
  log "OK: APK über den Fernzugriff installiert (DroidPlay.apk, $(( $(stat -c %s "$GITHUB_WORKSPACE/Build/DroidPlay.apk") / 1048576 )) MB)"
else
  fail "APK über den Fernzugriff: $(tail -n2 "$OUT/remote-install.txt")"
fi
# OBB the way the installers (DroidLink.exe, Unreal) do it.
OBB=main.7.com.bollshii.test.obb
OBB_DIR=/sdcard/Android/obb/com.bollshii.test
head -c 31457280 /dev/urandom > "$OUT/$OBB"
A -s $R shell mkdir -p $OBB_DIR > /dev/null 2>&1
start=$(date +%s)
TT=600 A -s $R push "$OUT/$OBB" $OBB_DIR/$OBB > "$OUT/remote-push.txt" 2>&1
secs=$(( $(date +%s) - start ))
SIZE=$(A shell stat -c %s $OBB_DIR/$OBB 2>/dev/null | tr -d '\r')
if [ "$SIZE" = "31457280" ]; then log "OK: OBB (30 MB) über den Fernzugriff kopiert (${secs} s)"; else fail "OBB über den Fernzugriff: Größe '$SIZE' ($(tail -n1 "$OUT/remote-push.txt"))"; fi
A shell rm -rf $OBB_DIR > /dev/null 2>&1
rm -f "$OUT/$OBB"

# A PC asks for access: the app shows it, "Erlauben" goes back to the server.
touch "$OUT/ask"
sleep 3
if seek "möchte zugreifen"; then
  log "OK: Anfrage eines PCs erscheint in der App"
  shot 9-pc-anfrage
  if xy=$(centre_exact "Erlauben"); then A shell input tap $xy; fi
  for i in $(seq 1 10); do [ -s "$OUT/hub-answer.txt" ] && break; sleep 1; done
  if grep -q "ALLOW abababab" "$OUT/hub-answer.txt" 2>/dev/null; then log "OK: „Erlauben“ geht an den Server"; else fail "Antwort auf die Anfrage: $(cat "$OUT/hub-answer.txt" 2>/dev/null)"; fi
else
  fail "Anfrage des PCs erscheint nicht in der App"
fi

# libadb in the release build: the app confirms its own key over ADB over TCP ("Für Neustarts vorbereiten").
if seek "Für Neustarts vorbereiten"; then
  xy=$(centre "Für Neustarts vorbereiten") && A shell input tap $xy
  for i in $(seq 1 25); do
    sleep 2
    dump
    grep -q "Bestätigt" "$OUT/ui.xml" && break
    # Android may ask "Allow USB debugging?" for the app's key.
    for t in "Always allow from this computer" "Immer von diesem Computer zulassen"; do xy=$(centre_exact "$t") && A shell input tap $xy; done
    for t in "Allow" "Zulassen"; do xy=$(centre_exact "$t") && { A shell input tap $xy; shot 10-adb-zulassen; }; done
  done
  seek "Bestätigt" > /dev/null
  if grep -q "Bestätigt" "$OUT/ui.xml"; then log "OK: App-Schlüssel beim eigenen adbd bestätigt (libadb)"; else fail "Schlüssel bestätigen: $(grep -o 'text="[^"]*\(Nicht\|Fehler\|fehl\|Exception\)[^"]*"' "$OUT/ui.xml" | head -n2)"; fi
  shot 11-schluessel
else
  fail "Knopf „Für Neustarts vorbereiten“ fehlt"
fi

# "Nach dem Neustart" (Restore.kt): what a restart of the phone undoes, set again through the app's own ADB
# connection. DroidPlay stands in for The Division; Shizuku (its GitHub release), Duo Fold Live and DroidIsland are real.
log "--- Nach dem Neustart ---"
A logcat -G 8M > /dev/null 2>&1 || true
G=com.bollshii.droidplay
DUO=org.duofold.live
ISL=com.bollshii.droidisland
OVR="OVERRIDE_LANDSCAPE_ORIENTATION_TO_REVERSE_LANDSCAPE OVERRIDE_ANY_ORIENTATION OVERRIDE_ANY_ORIENTATION_TO_USER"
rc_count() { A logcat -d -s DroidLink:I 2>/dev/null | grep -c "Neustart-Check $1"; }
# Result of one check from the app's log ("OK verbunden …", "FIXED neu gesetzt" …).
step() { grep "Neustart-Check $1: " "$OUT/neustart.txt" | tail -n1 | sed "s/.*Neustart-Check $1: //"; }
SHZ_OK=""
url=$(curl -sfL ${GH_TOKEN:+-H "Authorization: Bearer $GH_TOKEN"} https://api.github.com/repos/RikkaApps/Shizuku/releases/latest | grep -o '"browser_download_url": *"[^"]*\.apk"' | head -n1 | cut -d'"' -f4)
if [ -n "$url" ] && curl -sfL -o "$OUT/shizuku.apk" "$url" && TT=300 A install -r "$OUT/shizuku.apk" > "$OUT/shizuku-install.txt" 2>&1 && grep -q Success "$OUT/shizuku-install.txt"; then
  SHZ_OK=1
  log "Shizuku installiert ($(basename "$url"))"
else
  log "HINWEIS: Shizuku nicht geladen oder installiert – Start nicht getestet"
fi
rm -f "$OUT/shizuku.apk"
TT=300 A install -r "$GITHUB_WORKSPACE/Build/DuoFoldLive.apk" > "$OUT/duo-install.txt" 2>&1
TT=300 A install -r "$GITHUB_WORKSPACE/Build/DroidIsland.apk" > "$OUT/island-install.txt" 2>&1
# The app may have started a check by itself after its key was confirmed: wait for it.
for i in $(seq 1 60); do [ "$(rc_count beginnt)" -le "$(rc_count fertig)" ] && break; sleep 2; done
# What a restart undoes: overrides gone (and the unwanted one on), overlay, notifications, accessibility services off.
A shell am compat reset --no-kill OVERRIDE_LANDSCAPE_ORIENTATION_TO_REVERSE_LANDSCAPE $G > /dev/null 2>&1
A shell am compat reset --no-kill OVERRIDE_ANY_ORIENTATION $G > /dev/null 2>&1
A shell am compat enable --no-kill OVERRIDE_ANY_ORIENTATION_TO_USER $G > "$OUT/compat-user.txt" 2>&1
A shell appops set $DUO SYSTEM_ALERT_WINDOW default > /dev/null 2>&1
A shell pm revoke $DUO android.permission.POST_NOTIFICATIONS > /dev/null 2>&1
A shell settings put secure enabled_accessibility_services $PKG/$PKG.ControlService
N0=$(rc_count fertig)
A shell am start -W -n "$PKG/.MainActivity" --es restore_game $G --ez restore_run true > /dev/null
for i in $(seq 1 60); do sleep 3; [ "$(rc_count fertig)" -gt "$N0" ] && break; done
A logcat -d -s DroidLink:I 2>/dev/null | grep "Neustart-Check" > "$OUT/neustart.txt"
if [ "$(rc_count fertig)" -gt "$N0" ]; then
  log "OK: Neustart-Check lief durch: $(grep 'Neustart-Check fertig' "$OUT/neustart.txt" | tail -n1 | sed 's/.*fertig: //')"
else
  fail "Neustart-Check wird nicht fertig: $(tail -n2 "$OUT/neustart.txt" | tr '\n' ' ')"
fi
if step adb | grep -q "^OK verbunden über Port 5555"; then log "OK: eigene ADB-Verbindung der App: $(step adb)"; else fail "ADB-Verbindung: $(step adb)"; fi
C=$(A shell dumpsys platform_compat | grep 'name=OVERRIDE_')
for f in OVERRIDE_LANDSCAPE_ORIENTATION_TO_REVERSE_LANDSCAPE OVERRIDE_ANY_ORIENTATION; do
  if echo "$C" | grep "name=$f;" | grep -q "$G=true"; then log "OK: $f gesetzt ($(step game:$f))"; else fail "$f nicht gesetzt: $(step game:$f)"; fi
done
if grep -q "Enabled change" "$OUT/compat-user.txt"; then
  if echo "$C" | grep "name=OVERRIDE_ANY_ORIENTATION_TO_USER;" | grep -q "$G=true"; then fail "OVERRIDE_ANY_ORIENTATION_TO_USER noch an: $(step game:OVERRIDE_ANY_ORIENTATION_TO_USER)"
  else log "OK: OVERRIDE_ANY_ORIENTATION_TO_USER wieder aus ($(step game:OVERRIDE_ANY_ORIENTATION_TO_USER))"; fi
else
  log "HINWEIS: OVERRIDE_ANY_ORIENTATION_TO_USER ließ sich im Emulator nicht einschalten: $(head -c 150 "$OUT/compat-user.txt")"
fi
SHZ_RUN=""
if [ -n "$SHZ_OK" ]; then
  A logcat -d -v threadtime 2>/dev/null | grep -iE "shizuku|app_process|killing|lowmemorykiller| F |DEBUG|libc|AndroidRuntime|adbd|cgroup" > "$OUT/shizuku-logcat.txt"
  if [ -n "$(A shell pidof shizuku_server | tr -d '\r')" ]; then
    SHZ_RUN=1
    log "OK: Shizuku läuft ($(step shizuku))"
  elif grep -q "shizuku_server pid is" "$OUT/shizuku-logcat.txt"; then
    # The starter ran and started the server, which did not stay up in the emulator (see shizuku-logcat.txt).
    log "HINWEIS: Shizuku-Startprogramm lief und startete den Server, der im Emulator aber nicht oben blieb: $(step shizuku)"
  else
    fail "Shizuku-Startprogramm lief nicht: $(step shizuku)"
  fi
fi
if grep -q Success "$OUT/duo-install.txt"; then
  if A shell appops get $DUO SYSTEM_ALERT_WINDOW | grep -q "SYSTEM_ALERT_WINDOW: allow"; then log "OK: Duo Fold Live darf über anderen Apps anzeigen ($(step duo:overlay))"; else fail "Overlay Duo Fold Live: $(step duo:overlay)"; fi
  if A shell dumpsys package $DUO | grep -q "POST_NOTIFICATIONS: granted=true"; then log "OK: Benachrichtigungen von Duo Fold Live erlaubt ($(step duo:notify))"; else fail "Benachrichtigungen Duo Fold Live: $(step duo:notify)"; fi
  if A shell settings get secure enabled_accessibility_services | grep -q "$DUO/"; then log "OK: Bedienungshilfe von Duo Fold Live eingetragen ($(step duo:a11y))"; else fail "Bedienungshilfe Duo Fold Live: $(step duo:a11y)"; fi
  log "Duo Fold Live im Emulator (ohne Scharnier, ohne Shizuku-Freigabe): $(step duo)"
  if step duo | grep -q "neu gestartet\|nach dem Neustart"; then
    if [ -n "$(A shell pidof $DUO | tr -d '\r')" ]; then log "OK: Duo Fold Live wurde neu gestartet"; else fail "Duo Fold Live läuft nach dem Neustart nicht"; fi
    TOP=$(A shell dumpsys activity activities | grep -m1 'topResumedActivity\|mResumedActivity' | tr -d '\r')
    if echo "$TOP" | grep -q "$PKG"; then log "OK: DroidLink danach wieder vorn"; else fail "DroidLink nicht wieder vorn: $TOP"; fi
  elif [ -n "$SHZ_RUN" ]; then
    fail "Duo Fold Live wurde nicht neu gestartet: $(step duo)"
  fi
else
  log "HINWEIS: Duo Fold Live nicht installiert: $(tail -n1 "$OUT/duo-install.txt")"
fi
if grep -q Success "$OUT/island-install.txt"; then
  if A shell settings get secure enabled_accessibility_services | grep -q "$ISL/"; then log "OK: Bedienungshilfe von DroidIsland eingetragen ($(step island))"; else fail "Bedienungshilfe DroidIsland: $(step island)"; fi
fi
if A shell settings get secure enabled_accessibility_services | grep -q "$PKG/"; then log "OK: andere Bedienungshilfen bleiben eingetragen"; else fail "Bedienungshilfe von DroidLink ist weg"; fi
seek "Nach dem Neustart" > /dev/null
shot 11b-nach-dem-neustart
A shell pm uninstall $DUO > /dev/null 2>&1
A shell pm uninstall $ISL > /dev/null 2>&1
PID=$(A shell pidof shizuku_server | tr -d '\r')
[ -n "$PID" ] && A shell kill $PID > /dev/null 2>&1
A shell pm uninstall moe.shizuku.privileged.api > /dev/null 2>&1
A shell settings put secure enabled_accessibility_services $PKG/$PKG.ControlService
for f in $OVR; do A shell am compat reset --no-kill $f $G > /dev/null 2>&1; done
A shell am start -W -n "$PKG/.MainActivity" > /dev/null

# Network change: the app reconnects by itself (server drops the control connection: stand-in restart).
kill $HUB_PID 2>/dev/null; sleep 2
python3 "$GITHUB_WORKSPACE/DroidLink/android/ci/hub-standin.py" "$OUT" >> "$OUT/hub-stdout.txt" 2>&1 &
HUB_PID=$!
for i in $(seq 1 90); do [ "$(grep -c ONLINE "$OUT/hub.log")" -ge 2 ] && break; sleep 1; done
if [ "$(grep -c ONLINE "$OUT/hub.log")" -ge 2 ]; then log "OK: App verbindet sich nach Abbruch selbst wieder"; else fail "App verbindet sich nach Abbruch nicht wieder"; fi

# ---------------------------------------------------------------- "PC steuern": the phone controls a PC
# A stand-in for DroidLink.exe --share (ci/pc-standin.py, PIN 123456) on the CI machine: test picture, cursor, two
# monitors and a 440 Hz tone; it logs what the app sends (pc.log). First in the network (10.0.2.2), then through the
# hub stand-in (DESK), which must find the same pairing.
log "--- PC steuern ---"
centre_desc() {
  local b
  b=$(grep -o "content-desc=\"$1\"[^>]*bounds=\"\[[0-9]*,[0-9]*\]\[[0-9]*,[0-9]*\]\"" "$OUT/ui.xml" | head -n1 | grep -o 'bounds="[^"]*"' | grep -o '[0-9]\+')
  [ -n "$b" ] || return 1
  set -- $b
  echo "$(( ($1 + $3) / 2 )) $(( ($2 + $4) / 2 ))"
}
pclog() { local n; n=$(grep -c "$1" "$OUT/pc.log" 2>/dev/null); echo "${n:-0}"; }
openssl req -x509 -newkey rsa:2048 -nodes -keyout "$OUT/pc-key.pem" -out "$OUT/pc-cert.pem" -days 2 -subj "/CN=DroidLink PC Test" > /dev/null 2>&1
rm -f "$OUT/pc.log" "$OUT/pc-info"
python3 "$GITHUB_WORKSPACE/DroidLink/android/ci/pc-standin.py" "$OUT" "$GITHUB_WORKSPACE/DroidLink/android/ci/pc-test.jpg" > "$OUT/pc-stdout.txt" 2>&1 &
PC_PID=$!
sleep 2
A logcat -c || true
# The viewer is full screen: without this Android first lays its "Viewing full screen" hint over everything.
A shell settings put secure immersive_mode_confirmations confirmed
A shell am start -n "$PKG/.MainActivity" --es desk_address 10.0.2.2:50510 --es desk_name CI-PC > /dev/null
for i in $(seq 1 20); do sleep 1; dump; grep -q 'Mit CI-PC koppeln' "$OUT/ui.xml" && break; done
shot 13-pc-pin
if grep -q 'Mit CI-PC koppeln' "$OUT/ui.xml"; then log "OK: Der PC fragt beim ersten Mal nach der PIN"; else fail "PIN-Abfrage erscheint nicht ($(tail -n2 "$OUT/pc.log" 2>/dev/null))"; fi
# The PIN field has the focus by itself; tap it anyway, type, "Koppeln".
for try in 1 2 3; do
  b=$(grep -o 'class="android.widget.EditText"[^>]*bounds="\[[0-9]*,[0-9]*\]\[[0-9]*,[0-9]*\]"' "$OUT/ui.xml" | head -n1 | grep -o 'bounds="[^"]*"' | grep -o '[0-9]\+' | tr '\n' ' ')
  if [ -n "$b" ]; then set -- $b; A shell input tap $(( ($1 + $3) / 2 )) $(( ($2 + $4) / 2 )); fi
  sleep 1
  A shell input text 123456
  sleep 1
  dump
  xy=$(centre_exact "Koppeln") && A shell input tap $xy
  for i in $(seq 1 8); do [ "$(pclog 'PIN OK')" -ge 1 ] && break 2; sleep 1; done
  dump
done
for i in $(seq 1 20); do [ "$(pclog 'ACK')" -ge 1 ] && break; sleep 1; done
if [ "$(pclog 'PIN OK')" -ge 1 ] && [ "$(pclog 'ACK')" -ge 1 ]; then log "OK: Mit der PIN gekoppelt, Bilder kommen an und werden bestätigt"; else fail "Kopplung/Bilder: $(tail -n3 "$OUT/pc.log" 2>/dev/null)"; fi
A logcat -d -s DroidLink:I > "$OUT/desk-logcat.txt" 2>/dev/null
if grep -q "erstes Bild 960x540" "$OUT/desk-logcat.txt"; then log "OK: Testbild des PCs dekodiert (960×540)"; else fail "Testbild nicht dekodiert: $(grep 'PC steuern' "$OUT/desk-logcat.txt" | tail -n2)"; fi
sleep 2
shot 14-pc-steuern
if grep -q "CONFIG 1440 70 30 1 0 wlan" "$OUT/pc.log"; then log "OK: Einstellungen im WLAN: 1440 px, 30 Bilder/s, Ton in voller Qualität"; else fail "CONFIG im WLAN: $(grep CONFIG "$OUT/pc.log" | tail -n1)"; fi
sleep 5 # the menu folds away

# Touch mode: tap = left click there, hold = right click, drag = drag with the left button.
A shell input tap $((W/2)) $((H/2))
sleep 1
M=$(grep ' MOVE ' "$OUT/pc.log" | tail -n1)
set -- $M
if [ "$(pclog 'BUTTON 0 1')" -ge 1 ] && [ "$(pclog 'BUTTON 0 0')" -ge 1 ] && [ "${3:-0}" -gt 30000 ] && [ "${3:-0}" -lt 35500 ] && [ "${4:-0}" -gt 30000 ] && [ "${4:-0}" -lt 35500 ]; then
  log "OK: Tippen in die Mitte = Klick in der Mitte des PC-Bildschirms (${3:-?},${4:-?})"
else
  fail "Tippen: $(grep -E 'MOVE|BUTTON' "$OUT/pc.log" | tail -n3 | tr '\n' ' ')"
fi
A shell input swipe $((W/2)) $((H/3)) $((W/2)) $((H/3)) 1000
sleep 1
if [ "$(pclog 'BUTTON 1 1')" -ge 1 ] && [ "$(pclog 'BUTTON 1 0')" -ge 1 ]; then log "OK: Halten = Rechtsklick"; else fail "Halten: $(grep BUTTON "$OUT/pc.log" | tail -n2 | tr '\n' ' ')"; fi
D0=$(pclog 'BUTTON 0 1')
A shell input swipe $((W/3)) $((H/2)) $((W*2/3)) $((H/2)) 800
sleep 1
if [ "$(pclog 'BUTTON 0 1')" -gt "$D0" ] && [ "$(grep -c ' MOVE ' "$OUT/pc.log")" -ge 4 ]; then log "OK: Ziehen = Ziehen mit gedrückter linker Taste"; else fail "Ziehen: $(tail -n3 "$OUT/pc.log" | tr '\n' ' ')"; fi

# Keyboard: characters as text, Enter as key.
A shell input text Hallo
sleep 1
A shell input keyevent 66
sleep 1
TYPED=$(grep ' TEXT ' "$OUT/pc.log" | awk '{print $3}' | tr -d '\n')
if echo "$TYPED" | grep -q "Hallo" && [ "$(pclog 'KEY 13 1')" -ge 1 ] && [ "$(pclog 'KEY 13 0')" -ge 1 ]; then log "OK: Tastatur: Text „$TYPED“ und Enter kommen am PC an"; else fail "Tastatur: Text „$TYPED“, $(grep KEY "$OUT/pc.log" | tail -n2 | tr '\n' ' ')"; fi

# Sound: the PC's tone is played here.
A logcat -d -s DroidLink:I > "$OUT/desk-logcat.txt" 2>/dev/null
if grep -q "Ton 48000 Hz, PCM" "$OUT/desk-logcat.txt"; then log "OK: Ton des PCs kommt an (48000 Hz, PCM)"; else fail "Ton: $(grep 'PC steuern' "$OUT/desk-logcat.txt" | tail -n2)"; fi
if grep -q "Ton läuft" "$OUT/desk-logcat.txt"; then log "OK: $(grep -o 'Ton läuft.*' "$OUT/desk-logcat.txt" | head -n1)"; else log "HINWEIS: Wiedergabe im Emulator nicht bestätigt (Emulator ohne Tonausgabe?)"; fi

# The PC has no picture (disconnected remote desktop): the app offers "Bildschirm wecken" (ACTION 1).
touch "$OUT/pc-info"
for i in $(seq 1 10); do sleep 1; dump; grep -q 'text="Bildschirm wecken"' "$OUT/ui.xml" && break; done
shot 15-pc-bildschirm-wecken
if xy=$(centre_exact "Bildschirm wecken"); then
  A shell input tap $xy
  sleep 1
  if [ "$(pclog 'ACTION 1')" -ge 1 ]; then log "OK: Getrennte Sitzung gemeldet, „Bildschirm wecken“ geht an den PC"; else fail "„Bildschirm wecken“ kommt nicht am PC an"; fi
else
  fail "Hinweis „Bildschirm wecken“ erscheint nicht"
fi
rm -f "$OUT/pc-info"

# Menu: quality "Sparsam".
dump
xy=$(centre_desc "Menü") && A shell input tap $xy
sleep 1
dump
xy=$(centre_exact "Normal") && A shell input tap $xy
sleep 1
dump
xy=$(centre "Sparsam (960 px") && A shell input tap $xy
sleep 1
if grep -q "CONFIG 960 50 15 1 0 wlan" "$OUT/pc.log"; then log "OK: Menü: Qualität „Sparsam“ geht an den PC"; else fail "Menü Qualität: $(grep CONFIG "$OUT/pc.log" | tail -n1)"; fi
shot 16-pc-menue

# In the background the pictures stop, the sound goes on (DeskService).
A shell input keyevent 3
for i in $(seq 1 10); do sleep 1; grep -q "CONFIG 960 50 0 1 0 wlan" "$OUT/pc.log" && break; done
if grep -q "CONFIG 960 50 0 1 0 wlan" "$OUT/pc.log"; then log "OK: Im Hintergrund keine Bilder mehr, Ton läuft weiter"; else fail "Hintergrund: $(grep CONFIG "$OUT/pc.log" | tail -n1)"; fi
if A shell dumpsys activity services "$PKG" | grep -q DeskService; then log "OK: Verbindung bleibt im Hintergrund (Vordergrunddienst)"; else fail "DeskService läuft im Hintergrund nicht"; fi

# Through the remote access server: the hub stand-in lists the PC and connects; the pairing from the network counts.
A shell am start -W -n "$PKG/.MainActivity" > /dev/null
sleep 2
if seek "Trennen"; then xy=$(centre_exact "Trennen") && A shell input tap $xy; fi
sleep 2
if [ "$(pclog 'GETRENNT wlan')" -ge 1 ]; then log "OK: „Trennen“ in der App beendet die Verbindung"; else fail "Trennen: $(tail -n2 "$OUT/pc.log" | tr '\n' ' ')"; fi
if seek "über den Fernzugriff-Server · gekoppelt"; then log "OK: Der Server bietet den PC in der Liste an"; else fail "PC fehlt in der Liste des Servers ($(grep DESKS "$OUT/hub.log" | tail -n1))"; fi
shot 17-pc-liste
A logcat -c || true
A shell am start -n "$PKG/.MainActivity" --es desk_hub cdcdcdcdcdcdcdcd --es desk_name CI-PC > /dev/null
for i in $(seq 1 20); do [ "$(pclog 'ACK 1 server')" -ge 1 ] && break; sleep 1; done
if [ "$(pclog 'TOKEN OK')" -ge 1 ] && [ "$(pclog 'ACK 1 server')" -ge 1 ]; then log "OK: Über den Server verbunden, ohne neue PIN (TLS bis zum PC)"; else fail "Über den Server: $(tail -n3 "$OUT/pc.log" | tr '\n' ' ') / $(tail -n2 "$OUT/hub.log" | tr '\n' ' ')"; fi
if grep -q "CONFIG 960 50 15 2 0 server" "$OUT/pc.log"; then log "OK: Über den Server sparsam: 960 px, 15 Bilder/s, Ton als ADPCM"; else fail "CONFIG über den Server: $(grep CONFIG "$OUT/pc.log" | tail -n1)"; fi
sleep 3
A logcat -d -s DroidLink:I > "$OUT/desk-logcat.txt" 2>/dev/null
if grep -q "Ton 48000 Hz, ADPCM" "$OUT/desk-logcat.txt"; then log "OK: ADPCM-Ton über den Server kommt an"; else fail "ADPCM-Ton: $(grep 'PC steuern' "$OUT/desk-logcat.txt" | tail -n2)"; fi
shot 18-pc-ueber-server
# "Trennen" sits fixed at the right of the menu. The menu folds away by itself 5 s after connecting; wait for
# that, then open it (opened by hand it stays).
sleep 4
dump
xy=$(centre_desc "Menü") && { A shell input tap $xy; sleep 1; dump; }
xy=$(centre_exact "Trennen") && A shell input tap $xy
for i in $(seq 1 6); do sleep 1; [ "$(pclog 'GETRENNT server')" -ge 1 ] && break; done
if [ "$(pclog 'GETRENNT server')" -ge 1 ]; then log "OK: „Trennen“ im Viewer"; else fail "Trennen im Viewer: $(tail -n2 "$OUT/pc.log" | tr '\n' ' ')"; fi
kill $PC_PID 2>/dev/null
cp "$OUT/pc.log" "$OUT/pc-log.txt" 2>/dev/null

# Optional: pairing with the emulator's wireless debugging (the PC-less setup). Depends on the emulator's Wi-Fi,
# so only a note if it does not work. In the emulator port 5555 stays closed afterwards (qemu pipe).
A reverse --remove tcp:5555 > /dev/null 2>&1
A shell settings put global adb_wifi_enabled 1
sleep 3
dump
for t in "Allow" "Zulassen"; do xy=$(centre_exact "$t") && A shell input tap $xy; done
# Developer options, scrolled to "Wireless debugging" (as the app's button does).
A shell am start -a android.settings.APPLICATION_DEVELOPMENT_SETTINGS --es :settings:fragment_args_key toggle_adb_wireless > /dev/null 2>&1
sleep 4
dump
PCODE=""
if grep -q 'text="Wireless debugging"' "$OUT/ui.xml" || seek "Wireless debugging"; then
  xy=$(centre_exact "Wireless debugging") && A shell input tap $xy
  sleep 3
  dump
  if xy=$(centre "Pair device with pairing code"); then
    A shell input tap $xy
    sleep 4
    dump
    shot 12-kopplungscode
    PCODE=$(grep -o 'text="[0-9]\{6\}"' "$OUT/ui.xml" | head -n1 | grep -o '[0-9]\{6\}')
  fi
fi
if [ -n "$PCODE" ]; then
  A shell am broadcast -n "$PKG/.ShellPairReceiver" --es code "$PCODE" > /dev/null
  sleep 30
  TT=60 A wait-for-device
  A shell dumpsys notification --noredact > "$OUT/notifications.txt" 2>/dev/null
  NOTE=$(grep -A2 'DroidLink: \(ADB über TCP\|Koppeln\)' "$OUT/notifications.txt" | grep -o 'android.text=String ([^)]*)' | head -n1)
  if grep -q "DroidLink: ADB über TCP ist an" "$OUT/notifications.txt" || echo "$NOTE" | grep -q "nicht eingeschaltet"; then
    log "OK: Koppeln mit dem Drahtlosen Debugging und TLS-Verbindung zum eigenen adbd ($NOTE)"
  else
    log "HINWEIS: Koppeln im Emulator: ${NOTE:-keine Meldung} (kein Fehler des Tests)"
  fi
else
  log "HINWEIS: Kopplungsdialog im Emulator nicht erreicht (WLAN des Emulators?) – Koppeln nicht getestet"
fi
kill $HUB_PID 2>/dev/null

A logcat -d -s DroidLink:* > "$OUT/logcat.txt" 2>/dev/null
A logcat -d -b crash > "$OUT/crash.log" 2>/dev/null || true
touch "$OUT/done"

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
if seek "CI-PC"; then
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

# Network change: the app reconnects by itself (server drops the control connection: stand-in restart).
kill $HUB_PID 2>/dev/null; sleep 2
python3 "$GITHUB_WORKSPACE/DroidLink/android/ci/hub-standin.py" "$OUT" >> "$OUT/hub-stdout.txt" 2>&1 &
HUB_PID=$!
for i in $(seq 1 90); do [ "$(grep -c ONLINE "$OUT/hub.log")" -ge 2 ] && break; sleep 1; done
if [ "$(grep -c ONLINE "$OUT/hub.log")" -ge 2 ]; then log "OK: App verbindet sich nach Abbruch selbst wieder"; else fail "App verbindet sich nach Abbruch nicht wieder"; fi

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

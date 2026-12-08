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

A logcat -d -s DroidLink:* > "$OUT/logcat.txt" 2>/dev/null
A logcat -d -b crash > "$OUT/crash.log" 2>/dev/null || true
touch "$OUT/done"

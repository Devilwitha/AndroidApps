#!/data/data/com.termux/files/usr/bin/bash
# Duo-Wächter – von DroidSetup erstellt (Schritt 7). Prüft jede Minute, ob Duo Fold Live arbeiten kann, und repariert:
#  - Shizuku läuft nicht (z. B. nach einem Neustart): startet es über ADB neu
#  - Duo-Bedienungshilfe aus: schaltet sie ein (vorher „Eingeschränkte Einstellungen“ freigeben)
#  - Duo-Bedienungshilfe abgestürzt („Crashed service“): schaltet sie aus und wieder ein
#  - Beim Zuklappen bleiben Apps wach, Duo ist von der Akku-Optimierung ausgenommen
#  - Hinweis im Log, solange ein Bild-im-Bild-Fenster offen ist (dann pausiert Duo)
# Shell-Rechte holt er sich über ADB (127.0.0.1:5555, offen bis zum nächsten Neustart) oder über Shizuku (rish).
#
# Pausieren: touch ~/.duo-guard-off   fortsetzen: rm ~/.duo-guard-off
# Log: ~/duo-guard.log                live ansehen: tmux attach -t duo-guard (verlassen: Strg+B, dann D)

DEV="${DUO_GUARD_DEVICE:-127.0.0.1:5555}"
ADB="${DUO_GUARD_ADB:-adb}"
RISH="${DUO_GUARD_RISH:-$HOME/rish}"
LOG="${DUO_GUARD_LOG:-$HOME/duo-guard.log}"
OFF="${DUO_GUARD_OFF:-$HOME/.duo-guard-off}"
PIDFILE="${DUO_GUARD_PID:-$HOME/.duo-guard.pid}"
ALIVE="${DUO_GUARD_ALIVE:-$HOME/.duo-guard.alive}"
INTERVAL="${DUO_GUARD_INTERVAL:-60}"
DUO=org.duofold.live
A11Y=$DUO/$DUO.StandaloneService
SHIZUKU=moe.shizuku.privileged.api
export RISH_APPLICATION_ID=com.termux

log() { echo "$(date '+%Y-%m-%d %H:%M:%S') $*" | tee -a "$LOG"; }

# Meldet einen Zustand nur, wenn er sich ändert – sonst stünde jede Minute dieselbe Zeile im Log.
state=
say() { [ "$1" = "$state" ] && return; state=$1; log "$2"; }

# Ein Befehl mit Shell-Rechten über den Weg, den connect gefunden hat.
CH=
S() {
  case "$CH" in
    adb) "$ADB" -s "$DEV" shell "$1" 2>/dev/null | tr -d '\r' ;;
    rish) timeout 60 "$RISH" -c "$1" 2>/dev/null </dev/null | tr -d '\r' ;;
    *) return 1 ;;
  esac
}

connect() {
  if [ "$("$ADB" -s "$DEV" get-state 2>/dev/null)" != device ]; then
    "$ADB" connect "$DEV" >/dev/null 2>&1
    sleep 1
  fi
  if [ "$("$ADB" -s "$DEV" get-state 2>/dev/null)" = device ]; then CH=adb; return 0; fi
  WHY="ADB $DEV: $("$ADB" -s "$DEV" get-state 2>&1 | head -n1 | cut -c1-80)"
  if [ -x "$RISH" ]; then
    out=$(timeout 20 "$RISH" -c 'id -u' 2>&1 </dev/null | tr -d '\r')
    case "$(printf '%s\n' "$out" | tail -n1)" in
      0|2000) CH=rish; return 0 ;;
    esac
    WHY="$WHY; Shizuku: $(printf '%s\n' "${out:-keine Antwort}" | head -n1 | cut -c1-100)"
  fi
  CH=
  return 1
}

shizuku_running() { [ -n "$(S 'pidof shizuku_server')" ]; }

check() {
  if [ -f "$OFF" ]; then say off "pausiert (~/.duo-guard-off löschen zum Fortsetzen)"; return; fi
  if ! connect; then
    say none "keine ADB-Verbindung ($DEV) und Shizuku nicht erreichbar – warte (am PC: DroidSetup Schritt 4 oder 7) [$WHY]"
    return
  fi
  if [ "$CH" = adb ]; then say adb "verbunden über ADB ($DEV)"; else say rish "verbunden über Shizuku (rish)"; fi

  # Shizuku: über rish läuft es ohnehin, über ADB lässt es sich neu starten.
  if [ "$CH" = adb ] && ! shizuku_running; then
    log "Shizuku läuft nicht – starte es neu"
    S "d=\$(dirname \$(pm path $SHIZUKU | head -n1 | cut -d: -f2)); for f in \$d/lib/*/libshizuku.so; do if [ -x \$f ]; then \$f >/dev/null 2>&1; break; fi; done" >/dev/null
    sleep 3
    if shizuku_running; then log "Shizuku läuft wieder"; else log "Shizuku ließ sich nicht starten"; fi
  fi

  # Duo-Bedienungshilfe: an und nicht abgestürzt.
  cur=$(S 'settings get secure enabled_accessibility_services')
  [ "$cur" = null ] && cur=
  case ":$cur:" in
    *":$A11Y:"*)
      if S 'dumpsys accessibility' | grep -i 'crashed' | grep -q "$DUO"; then
        log "Duo-Bedienungshilfe ist abgestürzt – schalte sie aus und wieder ein"
        rest=$(printf '%s\n' "$cur" | tr ':' '\n' | grep -Fvx "$A11Y" | grep -v '^$' | paste -sd: -)
        if [ -n "$rest" ]; then S "settings put secure enabled_accessibility_services $rest" >/dev/null
        else S 'settings delete secure enabled_accessibility_services' >/dev/null; fi
        sleep 2
        S "settings put secure enabled_accessibility_services $cur" >/dev/null
        S 'settings put secure accessibility_enabled 1' >/dev/null
      fi
      ;;
    *)
      log "Duo-Bedienungshilfe ist aus – schalte sie ein"
      S "appops set $DUO ACCESS_RESTRICTED_SETTINGS allow" >/dev/null
      S "settings put secure enabled_accessibility_services ${cur:+$cur:}$A11Y" >/dev/null
      S 'settings put secure accessibility_enabled 1' >/dev/null
      ;;
  esac

  # Beim Zuklappen wach bleiben, Duo ohne Akku-Optimierung.
  if [ "$(S 'settings get system fold_lock_behavior_setting')" != stay_awake_on_fold_key ]; then
    S 'settings put system fold_lock_behavior_setting stay_awake_on_fold_key' >/dev/null
    log "Zuklappen: Apps bleiben wach (fold_lock_behavior_setting) wieder gesetzt"
  fi
  if ! S 'cmd deviceidle whitelist' | grep -q "$DUO"; then
    S "cmd deviceidle whitelist +$DUO" >/dev/null
    log "Duo: Akku-Ausnahme wieder gesetzt"
  fi

  # Bild-im-Bild pausiert Duo: einmal melden, solange es offen ist.
  if [ -n "$(S 'dumpsys activity activities | grep -m1 -E "(windowingMode|mode)=pinned"')" ]; then
    [ "$pip" = 1 ] || log "Hinweis: Ein Bild-im-Bild-Fenster ist offen – Duo pausiert, solange es offen ist"
    pip=1
  else
    pip=0
  fi
}

trim_log() {
  if [ -f "$LOG" ] && [ "$(wc -l < "$LOG")" -gt 3000 ]; then
    tail -n 1500 "$LOG" > "$LOG.tmp" && mv "$LOG.tmp" "$LOG"
  fi
}

# Nur ein Wächter gleichzeitig: der neueste trägt sich ein, ein älterer merkt das und beendet sich.
# (Ein Signal an den alten ginge nicht immer – über run-as gestartete Prozesse dürfen die der App nicht beenden.)
[ -z "$DUO_GUARD_ONCE" ] && echo $$ > "$PIDFILE"

pip=0
log "Duo-Wächter gestartet (PID $$, prüft alle ${INTERVAL}s)"
while true; do
  if [ -z "$DUO_GUARD_ONCE" ] && [ "$(cat "$PIDFILE" 2>/dev/null)" != "$$" ]; then
    log "abgelöst von einem neu gestarteten Wächter (PID $(cat "$PIDFILE" 2>/dev/null)) – beende PID $$"
    exit 0
  fi
  # Lebenszeichen für DroidSetup (Sekunden seit 1970).
  date +%s > "$ALIVE"
  check
  trim_log
  [ -n "$DUO_GUARD_ONCE" ] && break
  sleep "$INTERVAL"
done

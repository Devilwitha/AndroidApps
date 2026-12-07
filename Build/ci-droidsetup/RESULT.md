# CI-Ergebnis DroidSetup (Schritt 7: Duo-Wächter)

Commit edf7d3e · 2026-12-07 18:09 UTC · Android 14 Emulator (Pixel 6)

**Status: FEHLGESCHLAGEN**

OK: Termux (GitHub) eingerichtet, run-as geht
OK: adb und tmux laufen in Termux (Android Debug Bridge version 1.0.41)
Port 5555 war schon offen
nach tcpip: service.adb.tcp.port= Port 5555 offen: ja
OK: Termux ist mit ADB verbunden (in der Termux-App, shell)
OK: Shizuku läuft (per ADB gestartet)
erster rish-Aufruf nach der Freigabe: Terminated   – zweiter Aufruf
FEHLER: rish geht nicht: Terminated  
FEHLER: rish im Hintergrund: Terminated  
OK: Skripte in Termux angelegt
OK: Wächter läuft (in Termux eingetippt)
OK: Wächter hat Bedienungshilfe und Zuklappen-Einstellung repariert
OK: andere Bedienungshilfen bleiben an
OK: Log: verbunden über ADB
OK: nach 57 s wieder eingeschaltet (prüft jede Minute)
OK: ohne ADB: repariert über Shizuku (rish)
OK: zweiter Start löst den laufenden Wächter ab (PID 8940)
OK: nach dem Neustart von Termux:Boot gestartet (2026-12-07 18:09:45 Duo-Wächter gestartet (PID 3985, prüft alle 60s))
2026-12-07 18:09:47 verbunden über ADB (127.0.0.1:5555)
2026-12-07 18:09:47 Shizuku läuft nicht – starte es neu
2026-12-07 18:09:50 Shizuku läuft wieder
2026-12-07 18:09:51 Duo: Akku-Ausnahme wieder gesetzt

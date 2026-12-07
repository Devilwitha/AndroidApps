# CI-Ergebnis DroidSetup (Schritt 7: Duo-Wächter)

Commit b8f5be2 · 2026-12-07 18:27 UTC · Android 14 Emulator (Pixel 6)

**Status: OK**

OK: Termux (GitHub) eingerichtet, run-as geht
OK: adb und tmux laufen in Termux (Android Debug Bridge version 1.0.41)
Port 5555 war schon offen
nach tcpip: service.adb.tcp.port= Port 5555 offen: ja
OK: Termux ist mit ADB verbunden (in der Termux-App, shell)
OK: Shizuku läuft (per ADB gestartet)
OK: Termux darf Shizuku nutzen (rish, Freigabe angetippt)
OK: rish geht auch mit Termux im Hintergrund
OK: Skripte in Termux angelegt
OK: Wächter läuft (in Termux eingetippt)
OK: Wächter hat Bedienungshilfe und Zuklappen-Einstellung repariert
OK: andere Bedienungshilfen bleiben an
OK: Log: verbunden über ADB
OK: nach 57 s wieder eingeschaltet (prüft jede Minute)
OK: ohne ADB, Termux im Hintergrund: repariert über Shizuku (rish)
OK: zweiter Start löst den laufenden Wächter ab (PID 8549)
OK: nach dem Neustart von Termux:Boot gestartet (2026-12-07 18:26:51 Duo-Wächter gestartet (PID 3888, prüft alle 60s))
2026-12-07 18:26:52 verbunden über ADB (127.0.0.1:5555)
2026-12-07 18:26:53 Shizuku läuft nicht – starte es neu
2026-12-07 18:26:56 Shizuku läuft wieder
2026-12-07 18:26:57 Duo: Akku-Ausnahme wieder gesetzt

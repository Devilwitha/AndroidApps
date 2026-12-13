# CI-Ergebnis DroidSetup (Schritt 7: Duo-Wächter)

Commit b975b48 · 2026-12-13 20:46 UTC · Android 14 Emulator (Pixel 6)

**Status: OK**

OK: Bildschirmfoto wie DroidSetup.exe ist ein sauberes PNG (1302840 Bytes)
OK: Termux (GitHub) eingerichtet, run-as geht
OK: adb und tmux laufen in Termux (Android Debug Bridge version 1.0.41)
Port 5555 war schon offen
nach tcpip: service.adb.tcp.port= Port 5555 offen: ja
OK: Termux ist mit ADB verbunden (in der Termux-App, shell)
OK: Shizuku läuft (per ADB gestartet)
erster rish-Aufruf nach der Freigabe: Request timeout. The connection between the current app (com.termux) and Shizuku app may be blocked  – zweiter Aufruf
OK: Termux darf Shizuku nutzen (rish, Freigabe angetippt)
OK: rish geht auch mit Termux im Hintergrund
OK: Skripte in Termux angelegt
OK: Wächter läuft (in Termux eingetippt)
OK: Wächter hat Bedienungshilfe und Zuklappen-Einstellung repariert
OK: andere Bedienungshilfen bleiben an
OK: Log: verbunden über ADB
OK: nach 57 s wieder eingeschaltet (prüft jede Minute)
OK: ohne ADB, Termux im Hintergrund: repariert über Shizuku (rish)
OK: zweiter Start löst den laufenden Wächter ab (PID 8313)
OK: nach dem Neustart von Termux:Boot gestartet (2026-12-13 20:46:07 Duo-Wächter gestartet (PID 3923, prüft alle 60s))
2026-12-13 20:46:09 verbunden über ADB (127.0.0.1:5555)
2026-12-13 20:46:09 Shizuku läuft nicht – starte es neu
2026-12-13 20:46:12 Shizuku läuft wieder
2026-12-13 20:46:13 Duo: Akku-Ausnahme wieder gesetzt

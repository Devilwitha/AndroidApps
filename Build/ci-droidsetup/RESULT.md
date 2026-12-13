# CI-Ergebnis DroidSetup (Schritt 7: Duo-Wächter)

Commit e22cb31 · 2026-12-13 20:55 UTC · Android 14 Emulator (Pixel 6)

**Status: OK**

OK: Bildschirmfoto wie DroidSetup.exe ist ein sauberes PNG (15580 Bytes)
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
OK: nach 58 s wieder eingeschaltet (prüft jede Minute)
OK: ohne ADB, Termux im Hintergrund: repariert über Shizuku (rish)
OK: zweiter Start löst den laufenden Wächter ab (PID 8347)
OK: nach dem Neustart von Termux:Boot gestartet (2026-12-13 20:55:18 Duo-Wächter gestartet (PID 3935, prüft alle 60s))
2026-12-13 20:55:20 verbunden über ADB (127.0.0.1:5555)
2026-12-13 20:55:20 Shizuku läuft nicht – starte es neu
2026-12-13 20:55:23 Shizuku läuft wieder
2026-12-13 20:55:24 Duo: Akku-Ausnahme wieder gesetzt

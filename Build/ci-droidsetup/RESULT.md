# CI-Ergebnis DroidSetup (Schritt 7: Duo-Wächter)

Commit e40b602 · 2026-12-13 20:16 UTC · Android 14 Emulator (Pixel 6)

**Status: OK**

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
OK: nach 59 s wieder eingeschaltet (prüft jede Minute)
OK: ohne ADB, Termux im Hintergrund: repariert über Shizuku (rish)
OK: zweiter Start löst den laufenden Wächter ab (PID 8462)
OK: nach dem Neustart von Termux:Boot gestartet (2026-12-13 20:15:08 abgelöst von einem neu gestarteten Wächter (PID 9587) – beende PID 8462)
2026-12-13 20:15:42 Duo: Akku-Ausnahme wieder gesetzt
2026-12-13 20:15:47 Duo-Bedienungshilfe ist aus – schalte sie ein
2026-12-13 20:15:47 Zuklappen: Apps bleiben wach (fold_lock_behavior_setting) wieder gesetzt
2026-12-13 20:15:47 Duo: Akku-Ausnahme wieder gesetzt

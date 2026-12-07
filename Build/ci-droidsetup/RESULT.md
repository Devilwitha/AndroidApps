# CI-Ergebnis DroidSetup (Schritt 7: Duo-Wächter)

Commit c77eed0 · 2026-12-07 17:57 UTC · Android 14 Emulator (Pixel 6)

**Status: FEHLGESCHLAGEN**

OK: Termux (GitHub) eingerichtet, run-as geht
OK: adb und tmux in Termux installiert
Port 5555 war schon offen
nach tcpip: service.adb.tcp.port= Port 5555 offen: ja
FEHLER: Termux bekommt keine ADB-Verbindung: CANNOT LINK EXECUTABLE "adb": cannot locate symbol "_ZNSt6__ndk113__hash_memoryEPKvm" referenced by "/data/data/com.termux/files/usr/bin/adb"... CANNOT LINK EXECUTABLE "adb": cannot locate symbol "_ZNSt6__ndk113__hash_memoryEPKvm" referenced by "/data/data/com.termux/files/usr/bin/adb"... CANNOT LIN
OK: Shizuku läuft (per ADB gestartet)
FEHLER: rish geht nicht: Terminated  
OK: Skripte in Termux angelegt
OK: Wächter läuft (in Termux eingetippt)
OK: Wächter hat Bedienungshilfe und Zuklappen-Einstellung repariert
OK: andere Bedienungshilfen bleiben an
FEHLER: Log ohne ADB-Verbindung
FEHLER: zweite Runde hat die Bedienungshilfe nicht eingeschaltet
OK: ohne ADB: repariert über Shizuku (rish)
OK: zweiter Start löst den laufenden Wächter ab (PID 8348)
OK: nach dem Neustart von Termux:Boot gestartet (2026-12-07 17:56:59 Duo-Wächter gestartet (PID 4041, prüft alle 60s))
2026-12-07 17:54:54 keine ADB-Verbindung (127.0.0.1:5555) und Shizuku nicht erreichbar – warte (am PC: DroidSetup Schritt 4 oder 7)
2026-12-07 17:55:23 abgelöst von einem neu gestarteten Wächter (PID 9632) – beende PID 8348
2026-12-07 17:56:59 Duo-Wächter gestartet (PID 4041, prüft alle 60s)
2026-12-07 17:57:01 keine ADB-Verbindung (127.0.0.1:5555) und Shizuku nicht erreichbar – warte (am PC: DroidSetup Schritt 4 oder 7)

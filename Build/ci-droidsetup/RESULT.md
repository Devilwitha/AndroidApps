# CI-Ergebnis DroidSetup (Schritt 7: Duo-Wächter)

Commit fc03157 · 2026-12-07 17:40 UTC · Android 14 Emulator (Pixel 6)

**Status: FEHLGESCHLAGEN**

OK: Termux (GitHub) eingerichtet, run-as geht
OK: adb und tmux in Termux installiert
ro.adb.secure=0 service.adb.tcp.port=
FEHLER: Termux bekommt keine ADB-Verbindung
OK: Shizuku läuft (per ADB gestartet)
FEHLER: rish geht nicht ()
OK: Skripte in Termux angelegt
Eintippen hat nicht geklappt – Start über run-as
OK: Wächter läuft (gestartet: run-as)
FEHLER: Wächter hat nichts repariert: com.example/.Other / sleep_on_fold_key
FEHLER: Liste der Bedienungshilfen: com.example/.Other
FEHLER: Log ohne ADB-Verbindung
FEHLER: zweite Runde hat die Bedienungshilfe nicht eingeschaltet
FEHLER: ohne ADB über Shizuku: 2026-12-07 17:36:22 Duo-Wächter gestartet (PID 9029, prüft alle 60s) 2026-12-07 17:36:24 keine ADB-Verbindung (127.0.0.1:5999) und Shizuku nicht erreichbar – warte (am PC: DroidSetup Schritt 4 oder 7) 
FEHLER: nach dem Neustart läuft kein Wächter (Termux:Boot)
2026-12-07 17:34:28 Duo-Wächter gestartet (PID 8321, prüft alle 60s)
2026-12-07 17:34:30 keine ADB-Verbindung (127.0.0.1:5555) und Shizuku nicht erreichbar – warte (am PC: DroidSetup Schritt 4 oder 7)
2026-12-07 17:37:15 Duo-Wächter gestartet (PID 3873, prüft alle 60s)
2026-12-07 17:37:17 keine ADB-Verbindung (127.0.0.1:5555) und Shizuku nicht erreichbar – warte (am PC: DroidSetup Schritt 4 oder 7)

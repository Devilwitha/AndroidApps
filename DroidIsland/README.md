# DroidIsland

Eine animierte „Island“ im iPhone-Stil für Android: eine schwarze Pille oben um die Frontkamera, die sich mit Feder-Animationen ausdehnt, wenn etwas passiert. Sie ist immer da, über allen Apps, und startet nach einem Neustart automatisch wieder.

## Was die Island zeigt

| Ereignis | Animation |
|---|---|
| Benachrichtigung | Pille wird breit: App-Icon, Titel und Text. Tippen öffnet die Nachricht. |
| Musik läuft | Kompakt: Albumcover links, animierter Equalizer rechts. Tippen öffnet die große Ansicht mit Titel, Fortschritt sowie Zurück, Play/Pause und Weiter. |
| Ladekabel an/ab | „Lädt“ mit Akkustand, sich füllender Batterie und Blitz |
| Lautlos/Vibration | Glocke beziehungsweise Vibrationssymbol mit Farbe |
| Fold aufklappen | Übergang wie beim faltbaren iPhone-Konzept: Die Seite, die das Außendisplay fortsetzt (Kameraseite), bleibt klar. Die neu aufgeklappte Seite erscheint zuerst als dunkler, durchscheinender Schleier, dann fließt die klare Fläche mit einem leichten Glanz vom Scharnier über den Bildschirm. Gleichzeitig gleitet die Island zur Innenkamera. Ohne Fold lässt es sich mit den Knöpfen „Aufklappen“ und „Zuklappen“ testen. Verzögerung und Dauer sind einstellbar; darunter zeigt die App, ob das Auf- und Zuklappen erkannt wurde. |

Auf dem Galaxy Z Fold sitzt die Kamera innen woanders als außen. Deshalb merkt sich DroidIsland die Position für jeden Bildschirm getrennt: zum Einstellen des Innenbildschirms aufklappen, für das Außendisplay zuklappen. Auf dem breiten Innenbildschirm wird die große Ansicht standardmäßig höchstens 440 dp breit, statt über beide Hälften zu reichen.

Unter **Große Ansicht** in der App lassen sich für Benachrichtigungen und die große Musikansicht einstellen: maximale Breite (bis zur vollen Bildschirmbreite), Höhe der Benachrichtigung, Höhe der Musikansicht, Eckenrundung und wie lange die Musikansicht offen bleibt.

Langes Drücken schließt die Island. Bei einem Tipp außerhalb klappt die große Musikansicht wieder zu.

## Einrichtung

1. `DroidIsland.apk` aus den Releases installieren und öffnen.
2. **Bedienungshilfe aktivieren**: Einstellungen → Bedienungshilfen → DroidIsland → ein. Damit erscheint die Island über allen Apps. Android hält diesen Dienst dauerhaft am Leben.
3. **Benachrichtigungszugriff erlauben**, für Benachrichtigungen und Musik.
4. Optional **„Immer im Hintergrund erlauben“** (Akku-Optimierung aus).
5. Mit den Knöpfen unter **Ausprobieren** alle Animationen testen. Breite, Höhe und Position lassen sich passend zur Kamera einstellen.

**„Eingeschränkte Einstellung“ / ausgegraut?** Ab Android 13 sperrt Android Bedienungshilfen und Benachrichtigungszugriff für Apps, die aus einer APK-Datei installiert wurden. So gibst du sie frei: App-Info → oben rechts ⋮ → **Eingeschränkte Einstellungen zulassen**, dann erneut aktivieren.

## Update aus der App

Unter **Einstellungen → Update** prüft die App die GitHub-Releases. Ist eine neuere Version da, lädt **„Jetzt aktualisieren“** die APK herunter und installiert sie.

- Beim ersten Mal fragt Android nach „Unbekannte Apps installieren“ und nach einer Bestätigung. Ab Android 12 laufen spätere Updates danach ohne Rückfrage durch.
- Ist „Beim Öffnen automatisch prüfen“ an, sucht die App bei jedem Öffnen nach einer neuen Version.
- Solange das Repo privat ist, braucht die App einen **GitHub-Token** zum Lesen der Releases. Du legst ihn auf github.com an: Settings → Developer settings → Fine-grained tokens, nur dieses Repo, Berechtigung „Contents: Read-only“. Dann trägst du ihn in der App ein. Er bleibt nur auf dem Handy gespeichert. Bei einem öffentlichen Repo ist kein Token nötig.
- Der Updater-Code liegt gemeinsam für alle Apps in `Shared/updater`.

## Datenschutz

DroidIsland liest keine Bildschirminhalte. Die Bedienungshilfe dient nur dazu, die Island über allen Apps zu zeichnen. Benachrichtigungen werden nur angezeigt und nicht gespeichert oder versendet. Die Internet-Berechtigung dient nur dem Update aus der App: Sie fragt die GitHub-Releases dieses Repos ab und lädt die neue APK. Sonst sendet die App nichts.

## Bauen

`./gradlew assembleRelease` baut die APK und kopiert sie nach `Build/DroidIsland.apk` im Hauptordner des Repos. Bei jedem Push baut GitHub Actions die App ([Workflow](../.github/workflows/build-droidisland.yml)), spielt alle Animationen in einem Android-14-Emulator ab (Screenshots in `Build/ci-droidisland/`) und veröffentlicht die APK als Release. Signiert wird mit denselben Secrets wie bei DroidAgent.

# Herkunft

Kopie des Quellcodes von **Duo Fold Live 3.6.0** (Paket `org.duofold.live`), damit diese Version gesichert ist. Der unveränderte Stand liegt im Tag `duofoldlive-upstream-v3.6.0` (Commit 935912e).

- Quelle: https://github.com/joeconsorti/duo-fold-live
- Tag: `v3.6.0` (Release „Duo Fold Live 3.6.0“, 2026-11-11)
- Commit: `bcbc560ab8edd6b02c82535ec1865589378719f7` – „Release alpha.111 as public stable 3.6.0“
- Kopiert am: 2026-12-08
- Lizenz: MIT, siehe [LICENSE](LICENSE) und [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md)

Der Ordner `.github/` stammt aus dem Original. In einem Unterordner führt GitHub diese Workflows nicht aus. Gebaut wird stattdessen mit `.github/workflows/build-duofoldlive.yml` im Haupt-Repo: Unit-Tests, Signatur mit dem eigenen Schlüssel (wie DroidAgent), Ergebnis `Build/DuoFoldLive.apk` und Release `duofoldlive-v…`.

## Eigene Änderungen

1. **Startbildschirm mit Google Discover** (Version `3.6.0-reconstructed-discoverfix.1`, versionCode 1367):
   One UI Home lässt sein Discover-Fenster (`GoogleDiscoverWindow`, Typ `DRAWN_APPLICATION`, Alpha 0) auch geschlossen „auf dem Bildschirm“. `HomeWindowEvidence.guard` meldete deshalb immer `HOME_WINDOW_FADED`, und auf dem Startbildschirm lief keine Animation. Solche absichtlich durchsichtigen Launcher-Fenster werden jetzt übersprungen (`transparentLauncherOverlay`, Test in `HomeOnlyEvidenceTest`).
2. **Gleiches Fenster beim Abgreifen des Startbildschirms** (Version `3.6.0-reconstructed-discoverfix.2`, versionCode 1368):
   Danach scheiterte die Aufnahme an `AppCaptureIdentity` mit `APP_WINDOW_INVISIBLE`, weil dasselbe Discover-Fenster `mShownAlpha=0` hat. Es wird dort ebenfalls übersprungen (Test in `AppCaptureIdentityTest`).

Wegen des anderen Signaturschlüssels lässt sich diese Version nicht über das Original installieren (und umgekehrt). Updates des Originals müssen hier übernommen und neu gebaut werden.

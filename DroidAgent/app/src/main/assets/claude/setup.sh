# Installs Claude Code for DroidAgent in Termux and signs in. Runs in a visible Termux session
# ("Claude Code installieren" in DroidAgent). Claude Code runs unmodified in Ubuntu (proot-distro),
# installed with Anthropic's official installer.
fail() {
  echo
  echo "FEHLER: $1"
  echo "Enter schließt dieses Fenster."
  read -r _
  exit 1
}
claude=/root/.local/bin/claude
echo "== Claude Code für DroidAgent =="
echo
echo "[1/4] proot-distro installieren"
# Without recommended packages: otherwise Python's pip pulls in clang, LLVM and Tk (about 675 MB instead of a few).
command -v proot-distro >/dev/null 2>&1 || pkg install -y --no-install-recommends proot-distro || pkg install -y proot-distro \
  || fail "proot-distro konnte nicht installiert werden."
echo
echo "[2/4] Ubuntu einrichten (einmalig, etwa 100 MB)"
proot-distro login ubuntu -- true >/dev/null 2>&1 || proot-distro install ubuntu || fail "Ubuntu konnte nicht installiert werden."
echo
echo "[3/4] Claude Code installieren (offizieller Installer von Anthropic)"
proot-distro login ubuntu -- bash -s <<'INSTALL' || fail "Claude Code konnte nicht installiert werden."
export DEBIAN_FRONTEND=noninteractive
if ! command -v curl >/dev/null 2>&1; then
  apt-get update && apt-get install -y curl ca-certificates || exit 1
fi
if [ ! -x /root/.local/bin/claude ]; then
  curl -fsSL https://claude.ai/install.sh | bash || exit 1
fi
/root/.local/bin/claude --version
INSTALL
echo
echo "[4/4] Mit deinem Claude-Konto anmelden"
if [ -n "${DROIDAGENT_NO_LOGIN:-}" ]; then
  echo "Anmeldung übersprungen (Test)."
elif proot-distro login ubuntu -- "$claude" auth status >/dev/null 2>&1; then
  echo "Bereits angemeldet."
else
  echo "Gleich erscheint ein Link: lange drücken → „Open URL“ und im Browser mit deinem Claude-Konto (Pro/Max) anmelden."
  echo "Zeigt die Seite danach einen Code: ihn hier einfügen (lange drücken → „Paste“) und Enter drücken."
  echo
  proot-distro login ubuntu -- "$claude" auth login || fail "Die Anmeldung wurde nicht abgeschlossen."
fi
echo
echo "Fertig. Zurück zu DroidAgent: Einstellungen → Claude-Anbindung → „Prüfen“."
echo "Enter schließt dieses Fenster."
read -r _

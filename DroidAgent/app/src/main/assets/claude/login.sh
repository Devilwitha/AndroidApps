# Signs Claude Code in with the Claude account. Runs in a visible Termux session. $1 = command that starts claude
mkdir -p "$HOME/.droidagent"
echo "== Claude Code anmelden =="
echo "Gleich erscheint ein Link: lange drücken → „Open URL“ und im Browser mit deinem Claude-Konto (Pro/Max) anmelden."
echo "Zeigt die Seite danach einen Code: ihn hier einfügen (lange drücken → „Paste“) und Enter drücken."
echo
eval "$1 auth login"
echo
echo "Zurück zu DroidAgent: Einstellungen → Claude-Anbindung → „Prüfen“."
echo "Enter schließt dieses Fenster."
read -r _

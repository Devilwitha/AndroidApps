# Remote Control for DroidAgent: Claude Code on the phone, controlled from claude.ai/code or the Claude app.
# Runs in a visible Termux session (Remote Control needs a terminal for its first-start and folder-trust questions).
# $1 command that starts claude, $2 model, $3 permission mode, $4 MCP configuration (JSON), $5 CLAUDE.md, $6 session name
cmd=$1
model=$2
mode=$3
mcp=$4
md=$5
name=$6
base="$HOME/.droidagent"
mkdir -p "$base"
echo $$ > "$base/remote.pid"
# DroidAgent's tools from .mcp.json without asking; no tool search (the tools are called directly).
settings_json='{"enableAllProjectMcpServers":true,"env":{"ENABLE_TOOL_SEARCH":"false","MCP_TOOL_TIMEOUT":"3600000"}}'

echo "== DroidAgent Remote Control =="
echo
echo "Gleich erscheint ein Link. Öffne claude.ai/code oder die Claude-App (z.B. am PC) und wähle „$name“."
echo "Leertaste zeigt einen QR-Code. Beim ersten Start fragt Claude Code nach: mit y bestätigen."
echo "Beenden: in DroidAgent „Remote-Sitzung beenden“ oder hier Strg+C."
echo

# The sessions run in Remote Control's current folder. With Ubuntu (the command's part up to "--", proot-distro
# login …) that folder lives inside Ubuntu, so it does not depend on the bound Termux folder; without "--" the
# command runs claude directly in Termux.
case "$cmd" in
  *" -- "*) wrap="${cmd%% -- *} --"; bin="${cmd#* -- }"; dir=/root/.droidagent-remote ;;
  *) wrap=""; bin="$cmd"; dir="$base/remote" ;;
esac
# Runs where claude runs: writes the session files, changes into the folder and starts claude.
inner='d=$1; umask 077; mkdir -p "$d" || exit 1
printf "%s\n" "$2" > "$d/.mcp.json"; printf "%s\n" "$3" > "$d/CLAUDE.md"; printf "%s\n" "$4" > "$d.settings.json"
cd "$d" || exit 1; shift 4; exec "$@"'
eval "$wrap sh -c \"\$inner\" sh \"\$dir\" \"\$mcp\" \"\$md\" \"\$settings_json\" $bin --model \"\$model\" remote-control --name \"\$name\" --settings \"\$dir.settings.json\" --permission-mode \"\$mode\""
code=$?
rm -f "$base/remote.pid"
echo
echo "Remote Control wurde beendet (Code $code)."
# Only in the visible session (a terminal): keep the window open to read the messages.
if [ -t 0 ]; then
  echo "Enter schließt dieses Fenster."
  read -r _
fi

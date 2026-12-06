# Remote Control for DroidAgent: Claude Code on the phone, controlled from claude.ai/code or the Claude app.
# Runs in a visible Termux session (Remote Control needs a terminal for its first-start and folder-trust questions).
# $1 command that starts claude, $2 model, $3 permission mode, $4 MCP configuration (JSON), $5 CLAUDE.md, $6 session name
cmd=$1
model=$2
mode=$3
name=$6
base="$HOME/.droidagent"
dir="$base/remote"
mkdir -p "$dir"
umask 077
printf '%s\n' "$4" > "$dir/.mcp.json"
printf '%s\n' "$5" > "$dir/CLAUDE.md"
# DroidAgent's tools from .mcp.json without asking; no tool search (the tools are called directly).
printf '%s\n' '{"enableAllProjectMcpServers":true,"env":{"ENABLE_TOOL_SEARCH":"false","MCP_TOOL_TIMEOUT":"3600000"}}' > "$base/remote-settings.json"
echo $$ > "$base/remote.pid"

echo "== DroidAgent Remote Control =="
echo
echo "Gleich erscheint ein Link. Öffne claude.ai/code oder die Claude-App (z.B. am PC) und wähle „$name“."
echo "Leertaste zeigt einen QR-Code. Beim ersten Start fragt Claude Code nach: mit y bestätigen."
echo "Beenden: in DroidAgent „Remote-Sitzung beenden“ oder hier Strg+C."
echo

# The sessions run in Remote Control's current folder: change into it inside Ubuntu, i.e. after the part of the
# command up to "--" (proot-distro login …). Without "--" the command runs claude directly.
case "$cmd" in
  *" -- "*) wrap="${cmd%% -- *} --"; bin="${cmd#* -- }" ;;
  *) wrap=""; bin="$cmd" ;;
esac
eval "$wrap sh -c 'cd \"\$1\" || exit 1; shift; exec \"\$@\"' sh \"\$dir\" $bin --model \"\$model\" remote-control --name \"\$name\" --settings \"\$base/remote-settings.json\" --permission-mode \"\$mode\""
code=$?
rm -f "$base/remote.pid"
echo
echo "Remote Control wurde beendet (Code $code)."
# Only in the visible session (a terminal): keep the window open to read the messages.
if [ -t 0 ]; then
  echo "Enter schließt dieses Fenster."
  read -r _
fi

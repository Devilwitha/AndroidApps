# Started by DroidAgent through Termux (RUN_COMMAND): connects to DroidAgent's local port and runs Claude Code
# with stdin and stdout on that connection (stream-json in both directions).
# $1 port  $2 token  $3 id  $4 command that starts claude  $5 system prompt  $6 MCP configuration  $7… claude arguments
port=$1 tok=$2 id=$3 cmd=$4
d="$HOME/.droidagent"
mkdir -p "$d" && chmod 700 "$d" || exit 91
printf '%s' "$5" > "$d/system.txt"
(umask 077 && printf '%s' "$6" > "$d/mcp.json")
# DroidAgent's tools are loaded right away (no extra ToolSearch step); long tool calls (approvals) don't time out.
printf '%s' '{"env":{"ENABLE_TOOL_SEARCH":"false","MCP_TOOL_TIMEOUT":"3600000"}}' > "$d/settings.json"
shift 6
if ! exec 3<>"/dev/tcp/127.0.0.1/$port"; then
  echo "DroidAgent ist auf Port $port nicht erreichbar." >&2
  exit 90
fi
printf 'DROIDAGENT %s %s %s\n' "$tok" "$id" "$$" >&3
exec 0<&3 1>&3 2>&1 3>&-
eval "exec $cmd \"\$@\""

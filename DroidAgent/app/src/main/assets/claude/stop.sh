# Ends a Claude Code process started by launch.sh, together with its child processes. $1 = process id
kids() {
  if command -v pgrep >/dev/null 2>&1; then pgrep -P "$1"; return; fi
  local s line rest
  for s in /proc/[0-9]*/stat; do
    read -r line < "$s" 2>/dev/null || continue
    rest=${line##*) }
    rest=${rest#* }
    if [ "${rest%% *}" = "$1" ]; then s=${s#/proc/}; echo "${s%/stat}"; fi
  done
}
stop_tree() {
  local c
  for c in $(kids "$1"); do stop_tree "$c"; done
  kill -TERM "$1" 2>/dev/null
}
[ -n "$1" ] || exit 0
stop_tree "$1"
sleep 2
kill -KILL "$1" 2>/dev/null
exit 0

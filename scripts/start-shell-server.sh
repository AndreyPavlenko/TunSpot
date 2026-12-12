#!/usr/bin/env bash
# Starts the privileged TunSpot server as the shell user (UID 2000) through adb. Replaces the running one.
set -euo pipefail

pkg=me.aap.tunspot
dir=/data/local/tmp/tunspot

adb get-state > /dev/null
apk="$(adb shell pm path "$pkg" | tr -d '\r' | sed -n 's/^package:\(.*\/base\.apk\)$/\1/p')" || true
if [[ -z "$apk" ]]; then
  echo "$pkg is not installed" >&2
  exit 1
fi

adb shell "apk='$apk' dir='$dir' sh -s" << 'EOF'
alive() { kill -0 "$1" 2> /dev/null && tr '\0' ' ' < "/proc/$1/cmdline" | grep -q ShellServer; }

pid="$(cat "$dir/server.pid" 2> /dev/null)"
rm -f "$dir/server.pid"
if [ -n "$pid" ] && alive "$pid"; then
  # The server stops its session and exits when the PID file is removed. If it is killed right away, the hotspot stays
  # up without the tunnel.
  echo "Stopping the previous server, PID $pid"
  i=0
  while alive "$pid" && [ $i -lt 40 ]; do sleep 1; i=$((i + 1)); done
  if alive "$pid"; then
    echo "The previous server does not respond, killing it. Check that the hotspot is off." >&2
    kill -9 "$pid"
  fi
fi

mkdir -p "$dir"
CLASSPATH="$apk" app_process / me.aap.tunspot.server.ShellServer --daemon > "$dir/server.log" 2>&1 < /dev/null &

i=0
while [ ! -s "$dir/server.pid" ] && [ $i -lt 25 ]; do sleep 0.2; i=$((i + 1)); done
pid="$(cat "$dir/server.pid" 2> /dev/null)"
if [ -n "$pid" ] && alive "$pid"; then
  echo "Server is running, PID $pid"
  status=0
else
  echo "Server failed to start" >&2
  status=1
fi
tail -n 10 "$dir/server.log"
exit $status
EOF

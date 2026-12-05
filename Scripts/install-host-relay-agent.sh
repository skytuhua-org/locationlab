#!/usr/bin/env bash
# Install a per-user launch agent that keeps the authorized USB host relay running.
set -euo pipefail
cd "$(dirname "$0")/.."

if [[ "$(uname -s)" != Darwin ]]; then
  echo 'host relay launch-agent installation requires macOS' >&2
  exit 2
fi

port="${1:-64028}"
if ! [[ "$port" =~ ^[0-9]+$ ]] || (( port < 1 || port > 65535 )); then
  echo 'usage: Scripts/install-host-relay-agent.sh [port]' >&2
  exit 2
fi

host_binary="$PWD/.build/release/locationlab-host"
helper_binary="$PWD/tools/location-helper/target/release/locationlab-location-helper"
if [[ ! -x "$host_binary" || ! -x "$helper_binary" ]]; then
  echo 'missing release binaries; run: swift build -c release --product locationlab-host && Scripts/build-location-helper.sh' >&2
  exit 1
fi

config_dir="$HOME/Library/Application Support/LocationLab"
launch_dir="$HOME/Library/LaunchAgents"
mkdir -p "$config_dir" "$launch_dir"
chmod 700 "$config_dir"

token_file="$config_dir/host-relay-token"
if [[ ! -s "$token_file" ]]; then
  python3 - <<'PY' > "$token_file"
import secrets
alphabet = 'ABCDEFGHJKLMNPQRSTUVWXYZ23456789'
print('-'.join(''.join(secrets.choice(alphabet) for _ in range(4)) for _ in range(4)))
PY
fi
chmod 600 "$token_file"
token="$(cat "$token_file")"

label="org.skytuhua.locationlab.hostrelay"
plist="$launch_dir/$label.plist"
HOST_BINARY="$host_binary" HELPER_BINARY="$helper_binary" TOKEN="$token" RELAY_PORT="$port" python3 - <<'PY' > "$plist"
import os
import plistlib
import sys

plistlib.dump({
    'Label': 'org.skytuhua.locationlab.hostrelay',
    'ProgramArguments': [
        os.environ['HOST_BINARY'], 'serve', 'usb', os.environ['HELPER_BINARY'],
        os.environ['TOKEN'], os.environ['RELAY_PORT'],
    ],
    'RunAtLoad': True,
    'KeepAlive': True,
    'ProcessType': 'Background',
    'StandardOutPath': os.path.expanduser('~/Library/Application Support/LocationLab/host-relay.log'),
    'StandardErrorPath': os.path.expanduser('~/Library/Application Support/LocationLab/host-relay.log'),
}, sys.stdout.buffer)
PY
chmod 600 "$plist"

domain="gui/$(id -u)"
launchctl bootout "$domain/$label" >/dev/null 2>&1 || true
launchctl bootstrap "$domain" "$plist"
launchctl kickstart -k "$domain/$label"

printf 'HOST_RELAY_AGENT_OK port=%s token=%s\n' "$port" "$token"
printf 'log=%s\n' "$config_dir/host-relay.log"

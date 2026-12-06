#!/usr/bin/env bash
# Install a per-user launch agent that keeps the host relay running.
set -euo pipefail
umask 077
cd "$(dirname "$0")/.."

if [[ "$(uname -s)" != Darwin ]]; then
  echo 'host relay launch-agent installation requires macOS' >&2
  exit 2
fi

port="${1:-64028}"
mode="${MODE:-usb}"
if ! [[ "$port" =~ ^[0-9]+$ ]] || (( port < 1 || port > 65535 )); then
  echo 'usage: Scripts/install-host-relay-agent.sh [port]' >&2
  exit 2
fi
if [[ "$mode" != usb && "$mode" != wifi ]]; then
  echo 'MODE must be usb or wifi' >&2
  exit 2
fi

config_dir="$HOME/Library/Application Support/LocationLab"
launch_dir="$HOME/Library/LaunchAgents"
mkdir -p "$config_dir" "$launch_dir"
chmod 700 "$config_dir"

pairing_file="$config_dir/lockdown-pairing.plist"
if [[ "$mode" == wifi && ! -s "$pairing_file" ]]; then
  echo 'missing Wi-Fi pairing record; run Scripts/setup-wireless.sh first' >&2
  exit 1
fi
if [[ "$mode" == wifi ]]; then
  chmod 600 "$pairing_file"
fi

host_binary="$PWD/.build/release/locationlab-host"
helper_binary="$PWD/tools/location-helper/target/release/locationlab-location-helper"
if [[ ! -x "$host_binary" || ! -x "$helper_binary" ]]; then
  echo 'missing release binaries; run: swift build -c release --product locationlab-host && Scripts/build-location-helper.sh' >&2
  exit 1
fi

launch_host_binary="$host_binary"
launch_helper_binary="$helper_binary"
if [[ "$mode" == wifi ]]; then
  Scripts/build-locationlab-relay-app.sh "$config_dir" "$host_binary" "$helper_binary"
  relay_bundle="$config_dir/LocationLab Relay.app/Contents/MacOS"
  launch_host_binary="$relay_bundle/locationlab-host"
  launch_helper_binary="$relay_bundle/locationlab-location-helper"
fi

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
domain="gui/$(id -u)"
launchctl bootout "$domain/$label" >/dev/null 2>&1 || true
for _ in {1..50}; do
  launchctl print "$domain/$label" >/dev/null 2>&1 || break
  sleep 0.2
done
HOST_BINARY="$launch_host_binary" HELPER_BINARY="$launch_helper_binary" TOKEN="$token" RELAY_PORT="$port" MODE="$mode" PAIRING_FILE="$pairing_file" python3 - <<'PY' > "$plist"
import os
import plistlib
import sys

mode = os.environ['MODE']
if mode == 'wifi':
    arguments = [
        os.environ['HOST_BINARY'], 'serve', 'wifi', os.environ['HELPER_BINARY'],
        os.environ['PAIRING_FILE'], os.environ['TOKEN'], os.environ['RELAY_PORT'],
    ]
else:
    arguments = [
        os.environ['HOST_BINARY'], 'serve', 'usb', os.environ['HELPER_BINARY'],
        os.environ['TOKEN'], os.environ['RELAY_PORT'],
    ]

job = {
    'Label': 'org.skytuhua.locationlab.hostrelay',
    'ProgramArguments': arguments,
    'RunAtLoad': True,
    'KeepAlive': True,
    'ProcessType': 'Interactive',
    'StandardOutPath': os.path.expanduser('~/Library/Application Support/LocationLab/host-relay.log'),
    'StandardErrorPath': os.path.expanduser('~/Library/Application Support/LocationLab/host-relay.log'),
}
if mode == 'wifi':
    job['AssociatedBundleIdentifiers'] = ['org.skytuhua.locationlab.relay']

plistlib.dump(job, sys.stdout.buffer)
PY
chmod 600 "$plist"

launchctl bootstrap "$domain" "$plist"
launchctl kickstart "$domain/$label"

if [[ "$mode" == wifi ]]; then
  printf 'HOST_RELAY_AGENT_OK mode=wifi port=%s\n' "$port"
else
  printf 'HOST_RELAY_AGENT_OK port=%s token=%s\n' "$port" "$token"
fi
printf 'log=%s\n' "$config_dir/host-relay.log"

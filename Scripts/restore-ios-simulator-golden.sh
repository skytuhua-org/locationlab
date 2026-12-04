#!/usr/bin/env bash
# Restore a stripped first-booted simulator image and print its UDID on stdout.
set -euo pipefail
cd "$(dirname "$0")/.."
[[ "$(uname -s)" == Darwin ]] || { echo 'simulator golden restore requires macOS and Xcode.' >&2; exit 1; }

archive="${1:-.build/ios-simulator-golden/ios-simulator-golden.tar.gz}"
[[ -s "$archive" ]] || { echo "ERROR: missing simulator golden archive $archive" >&2; exit 1; }

metadata="${2:-$(dirname "$archive")/simulator-golden.env}"
[[ -s "$metadata" ]] || { echo "ERROR: missing simulator golden metadata $metadata" >&2; exit 1; }
udid="$(sed -n 's/^SIMULATOR_GOLDEN_UDID=//p' "$metadata" | head -1)"
if [[ ! "$udid" =~ ^[0-9A-Fa-f]{8}-[0-9A-Fa-f]{4}-[0-9A-Fa-f]{4}-[0-9A-Fa-f]{4}-[0-9A-Fa-f]{12}$ ]]; then
  echo "ERROR: invalid simulator golden UDID in $metadata" >&2
  exit 1
fi
udid="$(printf '%s' "$udid" | tr '[:lower:]' '[:upper:]')"

devices_dir="$HOME/Library/Developer/CoreSimulator/Devices"
mkdir -p "$devices_dir"
if [[ -e "$devices_dir/$udid" ]]; then
  echo "ERROR: simulator destination already exists: $devices_dir/$udid" >&2
  exit 1
fi

echo "Restoring pre-booted simulator $udid" >&2
tar -xf "$archive" -C "$devices_dir"
[[ -f "$devices_dir/$udid/device.plist" ]] || { echo 'ERROR: restored simulator lacks device.plist' >&2; exit 1; }

python3 - "$udid" <<'PY'
import json
import os
import subprocess
import sys
import time

udid = sys.argv[1]
last_error = None
for restart_attempt in range(2):
    for _ in range(20):
        try:
            data = json.loads(subprocess.check_output(['xcrun', 'simctl', 'list', 'devices', '-j'], stderr=subprocess.DEVNULL))
            device = next((d for devices in data['devices'].values() for d in devices if d['udid'].upper() == udid), None)
            if device and device.get('isAvailable'):
                print(f'Restored simulator is available: {device["name"]}', file=sys.stderr)
                raise SystemExit(0)
        except SystemExit:
            raise
        except Exception as error:
            last_error = error
        time.sleep(0.25)
    if restart_attempt == 0 and os.environ.get('CI') == 'true':
        print('Simulator not visible; restarting CoreSimulatorService in CI', file=sys.stderr)
        subprocess.run(['pkill', '-f', 'CoreSimulatorService'], stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
        time.sleep(1)
        continue
    break
raise SystemExit(f'ERROR: restored simulator is not visible/available to simctl: {last_error}')
PY

printf '%s\n' "$udid"

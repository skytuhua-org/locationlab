#!/usr/bin/env bash
# Restore a stripped first-booted simulator image and print its UDID on stdout.
set -euo pipefail
cd "$(dirname "$0")/.."
[[ "$(uname -s)" == Darwin ]] || { echo 'simulator golden restore requires macOS and Xcode.' >&2; exit 1; }

archive="${1:-.build/ios-simulator-golden/ios-simulator-golden.tar.xz}"
[[ -s "$archive" ]] || { echo "ERROR: missing simulator golden archive $archive" >&2; exit 1; }

udid="$(python3 - "$archive" <<'PY'
import re
import sys
import tarfile
from pathlib import PurePosixPath

archive = sys.argv[1]
roots = set()
try:
    with tarfile.open(archive, 'r:xz') as tar:
        for member in tar:
            parts = PurePosixPath(member.name).parts
            if parts and parts[0] == '.':
                parts = parts[1:]
            if not parts or '..' in parts or member.name.startswith('/'):
                raise SystemExit(f'ERROR: unsafe archive member {member.name!r}')
            if len(parts) == 1:
                if not member.isdir():
                    raise SystemExit(f'ERROR: unsafe archive member {member.name!r}')
            elif len(parts) < 2:
                raise SystemExit(f'ERROR: unsafe archive member {member.name!r}')
            roots.add(parts[0])
except (tarfile.TarError, EOFError, OSError) as error:
    raise SystemExit(f'ERROR: unreadable simulator golden archive: {error}')
if len(roots) != 1 or not re.fullmatch(r'[0-9A-Fa-f]{8}-(?:[0-9A-Fa-f]{4}-){3}[0-9A-Fa-f]{12}', next(iter(roots))):
    raise SystemExit(f'ERROR: expected exactly one simulator UDID archive root, got {sorted(roots)!r}')
print(next(iter(roots)).upper())
PY
)"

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

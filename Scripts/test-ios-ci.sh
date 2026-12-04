#!/usr/bin/env bash
# Select one available iPhone simulator on a dedicated test machine; never target a physical device.
set -euo pipefail
cd "$(dirname "$0")/.."
[[ "$(uname -s)" == Darwin ]] || { echo 'iOS UI tests require macOS and Xcode.' >&2; exit 1; }
if [[ -z "${SIMULATOR_ID:-}" ]]; then
  SIMULATOR_ID="$(xcrun simctl list devices available -j | python3 -c '
import json, re, sys
candidates = []
for runtime, devices in json.load(sys.stdin).get("devices", {}).items():
    m = re.fullmatch(r"com\.apple\.CoreSimulator\.SimRuntime\.iOS-([0-9]+(?:-[0-9]+)*)", runtime)
    if not m:
        continue
    version = tuple(int(part) for part in m.group(1).split("-"))
    for d in devices:
        if d.get("isAvailable", True) and d.get("name", "").startswith("iPhone") and d.get("udid"):
            candidates.append((version, d.get("state") == "Booted", d["name"], d["udid"]))
if not candidates:
    sys.exit("No available iPhone simulator. Install an iOS simulator runtime in Xcode.")
print(max(candidates)[3])
')"
fi
export SIMULATOR_ID
echo "Using dedicated iPhone simulator $SIMULATOR_ID"
xcrun simctl bootstatus "$SIMULATOR_ID" -b
exec Scripts/test-ios.sh

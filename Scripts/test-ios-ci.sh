#!/usr/bin/env bash
# Create or use one dedicated iPhone simulator; never target a physical device.
set -euo pipefail
cd "$(dirname "$0")/.."
[[ "$(uname -s)" == Darwin ]] || { echo 'iOS UI tests require macOS and Xcode.' >&2; exit 1; }

created_simulator=0
runtime_name='operator supplied'
device_type_name='operator supplied'
if [[ -z "${SIMULATOR_ID:-}" ]]; then
  IFS=$'\t' read -r runtime_identifier runtime_name device_type_identifier device_type_name < <(python3 Scripts/simulator.py plan --shell)
  simulator_name="LocationLab-CI-$$"
  SIMULATOR_ID="$(xcrun simctl create "$simulator_name" "$device_type_identifier" "$runtime_identifier")"
  created_simulator=1
fi
export SIMULATOR_ID

cleanup() {
  if [[ "$created_simulator" == 1 ]]; then
    xcrun simctl shutdown "$SIMULATOR_ID" >/dev/null 2>&1 || true
    xcrun simctl delete "$SIMULATOR_ID" >/dev/null 2>&1 || true
  fi
}
trap cleanup EXIT

echo "Using dedicated iPhone simulator $SIMULATOR_ID runtime='$runtime_name' device_type='$device_type_name'"
xcrun simctl bootstatus "$SIMULATOR_ID" -b
Scripts/test-ios.sh "$@"

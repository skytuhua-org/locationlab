#!/usr/bin/env bash
set -euo pipefail

# LocationLab Android Emulator live qualification script (M0/M7).
# Runs against a booted official Android Emulator phone AVD.
# Usage: ./scripts/qualify-emulator.sh [--output ./build/evidence]

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
WORKSPACE_DIR="$(cd "$SCRIPT_DIR/.." && pwd)"
OUTPUT_DIR="$WORKSPACE_DIR/build/evidence"

while [[ $# -gt 0 ]]; do
  case "$1" in
    --output)
      OUTPUT_DIR="$2"
      shift 2
      ;;
    --matrix)
      # Accepted for CLI parity with plan section 16.2
      shift 2
      ;;
    *)
      echo "Unknown argument: $1" >&2
      exit 2
      ;;
  esac
done

mkdir -p "$OUTPUT_DIR"
cd "$WORKSPACE_DIR"

echo "=== 1. Verifying booted Android Emulator via adb ==="
adb devices -l | tee "$OUTPUT_DIR/adb-devices.txt"
SERIAL="$(adb devices | awk '/^emulator-[0-9]+[[:space:]]+device$/ {print $1; exit}')"
if [[ -z "$SERIAL" ]]; then
  echo "ERROR: No booted Android Emulator found (expected emulator-<port> in 'device' state)." >&2
  exit 1
fi
echo "Selected emulator: $SERIAL"

adb -s "$SERIAL" shell getprop ro.build.fingerprint | tr -d '\r' | tee "$OUTPUT_DIR/image-fingerprint.txt"
adb -s "$SERIAL" shell getprop ro.build.version.sdk | tr -d '\r' | tee "$OUTPUT_DIR/api-level.txt"
find /tmp /run "$HOME" -maxdepth 4 -name 'pid_*.ini' 2>/dev/null | tee "$OUTPUT_DIR/pid-ini-paths.txt" || true

echo "=== 2. Building and installing Controller & Observer APKs ==="
./gradlew :controller-app:assembleDebug :observer-app:assembleDebug
adb -s "$SERIAL" install -r -g controller-app/build/outputs/apk/debug/controller-app-debug.apk
adb -s "$SERIAL" install -r -g observer-app/build/outputs/apk/debug/observer-app-debug.apk

adb -s "$SERIAL" shell pm grant org.locationlab.androidemulator.controller android.permission.ACCESS_FINE_LOCATION || true
adb -s "$SERIAL" shell pm grant org.locationlab.androidemulator.controller android.permission.ACCESS_COARSE_LOCATION || true
adb -s "$SERIAL" shell pm grant org.locationlab.androidemulator.observer android.permission.ACCESS_FINE_LOCATION || true
adb -s "$SERIAL" shell pm grant org.locationlab.androidemulator.observer android.permission.ACCESS_COARSE_LOCATION || true

echo "=== 3. Verifying Controller APK launches cleanly on AVD ==="
adb -s "$SERIAL" shell am start -W -n org.locationlab.androidemulator.controller/.MainActivity | tee "$OUTPUT_DIR/controller-launch.txt"
sleep 2
CTRL_PID="$(adb -s "$SERIAL" shell pidof org.locationlab.androidemulator.controller | tr -d '\r' || true)"
if [[ -z "$CTRL_PID" ]]; then
  echo "ERROR: Controller APK did not stay running after launch." >&2
  adb -s "$SERIAL" logcat -d -t 100 > "$OUTPUT_DIR/controller-crash-logcat.txt" || true
  exit 1
fi
echo "Controller APK running (pid=$CTRL_PID)"

echo "=== 4. Launching ObserverActivity in foreground ==="
adb -s "$SERIAL" shell am start -W -n org.locationlab.androidemulator.observer/.ObserverActivity | tee "$OUTPUT_DIR/observer-launch.txt"
sleep 2

echo "=== 5. Running live M0/M7 host-to-emulator qualification probes ==="
./gradlew :verification:runLiveQualification -PqualificationOutputDir="$OUTPUT_DIR"

echo "=== 6. Running independent Observer guest instrumentation test ==="
./gradlew :observer-app:connectedDebugAndroidTest

echo "=== 7. Capturing guest sensorservice & location diagnostics ==="
adb -s "$SERIAL" shell dumpsys sensorservice | head -n 120 > "$OUTPUT_DIR/dumpsys-sensorservice.txt" || true
adb -s "$SERIAL" shell dumpsys location | head -n 120 > "$OUTPUT_DIR/dumpsys-location.txt" || true

echo "=== Live Android Emulator Qualification PASSED ==="
echo "Evidence written to: $OUTPUT_DIR"
ls -la "$OUTPUT_DIR"

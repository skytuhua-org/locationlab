#!/usr/bin/env bash
set -euo pipefail
umask 077

if [[ "$#" -ne 3 ]]; then
  echo 'usage: Scripts/build-locationlab-relay-app.sh <config-directory> <host-binary> <helper-binary>' >&2
  exit 2
fi

config_dir="$1"
host_binary="$2"
helper_binary="$3"
expected_config_dir="$HOME/Library/Application Support/LocationLab"
if [[ "$config_dir" != "$expected_config_dir" ]]; then
  echo 'bundle destination must be the LocationLab Application Support directory under HOME' >&2
  exit 2
fi
if [[ ! -x "$host_binary" || ! -x "$helper_binary" ]]; then
  echo 'host and helper binaries must be executable' >&2
  exit 1
fi

bundle="$config_dir/LocationLab Relay.app"
contents="$bundle/Contents"
macos="$contents/MacOS"
rm -rf "$bundle"
mkdir -p "$macos"
cp "$host_binary" "$macos/locationlab-host"
cp "$helper_binary" "$macos/locationlab-location-helper"
chmod 700 "$macos/locationlab-host" "$macos/locationlab-location-helper"

python3 - "$contents/Info.plist" <<'PY'
import plistlib
import sys

with open(sys.argv[1], "wb") as info:
    plistlib.dump({
        "CFBundleIdentifier": "org.skytuhua.locationlab.relay",
        "CFBundleName": "LocationLab Relay",
        "CFBundleDisplayName": "LocationLab Relay",
        "CFBundleExecutable": "locationlab-host",
        "CFBundlePackageType": "APPL",
        "CFBundleVersion": "1",
        "CFBundleShortVersionString": "1",
        "LSUIElement": True,
        "LSBackgroundOnly": True,
        "NSLocalNetworkUsageDescription": "Control your iPhone's location over Wi-Fi.",
        "NSBonjourServices": ["_locationlab._tcp", "_remotepairing._tcp"],
    }, info)
PY
chmod 600 "$contents/Info.plist"

signing_identity="-"
identities="$(security find-identity -v -p codesigning 2>/dev/null || true)"
if [[ "$identities" == *"Apple Development:"* ]]; then
  signing_identity="Apple Development"
fi
codesign --force --deep --sign "$signing_identity" "$bundle"

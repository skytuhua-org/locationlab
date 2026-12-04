#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
configuration="${BUILD_CONFIGURATION:-Debug}"
case "$configuration" in Debug|Release) ;; *) echo 'BUILD_CONFIGURATION must be Debug or Release.' >&2; exit 2;; esac
Scripts/generate-xcode.sh
for scheme in LocationLab LocationObserver; do
  xcodebuild -project LocationLab.xcodeproj -scheme "$scheme" -configuration "$configuration" \
    -sdk iphonesimulator -destination 'generic/platform=iOS Simulator' \
    CODE_SIGNING_ALLOWED=NO build
done

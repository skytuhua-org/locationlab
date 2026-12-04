#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
Scripts/generate-xcode.sh
for scheme in LocationLab LocationObserver; do
  xcodebuild -project LocationLab.xcodeproj -scheme "$scheme" -configuration Debug \
    -sdk iphonesimulator -destination 'generic/platform=iOS Simulator' \
    CODE_SIGNING_ALLOWED=NO build
done

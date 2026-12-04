#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
: "${SIMULATOR_ID:?Set SIMULATOR_ID to a UUID from xcrun simctl list devices available}"
Scripts/generate-xcode.sh
xcodebuild -project LocationLab.xcodeproj -scheme LocationLab -configuration Debug \
  -destination "platform=iOS Simulator,id=${SIMULATOR_ID}" \
  -parallel-testing-enabled NO CODE_SIGNING_ALLOWED=NO test

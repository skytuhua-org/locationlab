#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
: "${SIMULATOR_ID:?Set SIMULATOR_ID to a UUID from xcrun simctl list devices available}"
[[ "$(uname -s)" == Darwin ]] || { echo 'iOS UI tests require macOS and Xcode.' >&2; exit 1; }
derived_data="${DERIVED_DATA_PATH:-.build/xcode}"
Scripts/generate-xcode.sh
mkdir -p .build/test-logs .build/test-results
log=".build/test-logs/locationlab-ui-tests.log"
result_dir="$(mktemp -d .build/test-results/locationlab-ui.XXXXXX)"
result_bundle="${result_dir}/LocationLabUI.xcresult"
set +e
xcodebuild -project LocationLab.xcodeproj -scheme LocationLab -configuration Debug \
  -destination "platform=iOS Simulator,id=${SIMULATOR_ID}" \
  -derivedDataPath "$derived_data" \
  -parallel-testing-enabled NO CODE_SIGNING_ALLOWED=NO \
  -resultBundlePath "$result_bundle" \
  "$@" test 2>&1 | tee "$log"
status=${PIPESTATUS[0]}
set -e
if [[ $status -ne 0 ]]; then
  echo "xcodebuild UI test failed with exit status $status; log: $log; result bundle: $result_bundle" >&2
  exit "$status"
fi
python3 Scripts/xctest_log_check.py "$log" --label 'integrated simulator UI XCTest'
echo "UI_TEST_RESULT_BUNDLE=$result_bundle"

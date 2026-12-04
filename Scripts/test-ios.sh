#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
: "${SIMULATOR_ID:?Set SIMULATOR_ID to a UUID from xcrun simctl list devices available}"
[[ "$(uname -s)" == Darwin ]] || { echo 'iOS UI tests require macOS and Xcode.' >&2; exit 1; }
derived_data="${DERIVED_DATA_PATH:-.build/xcode}"
products_root="${TEST_PRODUCTS_ROOT:-.build/xcode-test-products/Build/Products}"
xctestrun="${XCTESTRUN_PATH:-}"
if [[ "${REQUIRE_TEST_PRODUCTS:-0}" == 1 && -z "$xctestrun" && -d "$products_root" ]]; then
  xctestrun="$(find "$products_root" -maxdepth 1 -name '*.xctestrun' -type f -print 2>/dev/null | sort | head -1)"
fi

use_test_products=0
if [[ "${REQUIRE_TEST_PRODUCTS:-0}" == 1 ]]; then
  if [[ -z "$xctestrun" || ! -f "$xctestrun" ]]; then
    echo "ERROR: reusable iOS test products are required but no .xctestrun was found in $products_root" >&2
    exit 1
  fi
  use_test_products=1
else
  Scripts/generate-xcode.sh
fi

mkdir -p .build/test-logs .build/test-results
log=".build/test-logs/locationlab-ui-tests.log"
result_dir="$(mktemp -d .build/test-results/locationlab-ui.XXXXXX)"
result_bundle="${result_dir}/LocationLabUI.xcresult"
set +e
if [[ "$use_test_products" == 1 ]]; then
  xcodebuild \
    -destination "platform=iOS Simulator,id=${SIMULATOR_ID}" \
    -parallel-testing-enabled NO \
    -resultBundlePath "$result_bundle" \
    "$@" -xctestrun "$xctestrun" test-without-building 2>&1 | tee "$log"
else
  xcodebuild -project LocationLab.xcodeproj -scheme LocationLab -configuration Debug \
    -destination "platform=iOS Simulator,id=${SIMULATOR_ID}" \
    -derivedDataPath "$derived_data" \
    -parallel-testing-enabled NO CODE_SIGNING_ALLOWED=NO \
    -resultBundlePath "$result_bundle" \
    "$@" test 2>&1 | tee "$log"
fi
status=${PIPESTATUS[0]}
set -e
if [[ $status -ne 0 ]]; then
  echo "xcodebuild UI test failed with exit status $status; log: $log; result bundle: $result_bundle" >&2
  exit "$status"
fi
python3 Scripts/xctest_log_check.py "$log" --label 'integrated simulator UI XCTest'
echo "UI_TEST_RESULT_BUNDLE=$result_bundle"

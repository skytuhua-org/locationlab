#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
[[ "$(uname -s)" == Darwin ]] || { echo 'iOS test-product builds require macOS and Xcode.' >&2; exit 1; }

derived_data="${TEST_DERIVED_DATA_PATH:-.build/xcode-test-products}"
products_dir="$derived_data/Build/Products"
archive="${TEST_PRODUCT_ARCHIVE:-.build/ios-test-products.tar}"
Scripts/generate-xcode.sh
mkdir -p .build/test-logs
log=".build/test-logs/locationlab-build-for-testing.log"
golden_log=".build/test-logs/ios-simulator-golden.log"
golden_pid=''

if [[ "${BUILD_SIMULATOR_GOLDEN:-0}" == 1 ]]; then
  Scripts/prepare-ios-simulator-golden.sh >"$golden_log" 2>&1 &
  golden_pid=$!
fi

xcodebuild -project LocationLab.xcodeproj -scheme LocationLab -configuration Debug \
  -destination 'generic/platform=iOS Simulator' \
  -derivedDataPath "$derived_data" \
  -parallel-testing-enabled NO CODE_SIGNING_ALLOWED=NO \
  build-for-testing 2>&1 | tee "$log"
status=${PIPESTATUS[0]}
if [[ $status -ne 0 ]]; then
  echo "xcodebuild build-for-testing failed with exit status $status; log: $log" >&2
  exit "$status"
fi

xctestrun_count="$(find "$products_dir" -maxdepth 1 -name '*.xctestrun' -type f -print 2>/dev/null | wc -l | tr -d ' ')"
if [[ "$xctestrun_count" != 1 ]]; then
  echo "ERROR: expected exactly one .xctestrun in $products_dir, found $xctestrun_count" >&2
  exit 1
fi
xctestrun="$(find "$products_dir" -maxdepth 1 -name '*.xctestrun' -type f -print 2>/dev/null | sort | head -1)"
for required in \
  "$products_dir/Debug-iphonesimulator/LocationLab.app" \
  "$products_dir/Debug-iphonesimulator/LocationLabUITests-Runner.app"; do
  [[ -d "$required" ]] || { echo "ERROR: missing test product $required" >&2; exit 1; }
done

rm -f "$archive"
tar -cf "$archive" -C "$products_dir" .
[[ -s "$archive" ]] || { echo "ERROR: empty test product archive $archive" >&2; exit 1; }

if [[ -n "$golden_pid" ]]; then
  if wait "$golden_pid"; then
    cat "$golden_log"
  else
    golden_status=$?
    cat "$golden_log" >&2 || true
    echo "ERROR: simulator golden preparation failed with exit status $golden_status; log: $golden_log" >&2
    exit "$golden_status"
  fi
fi

echo "IOS_TEST_PRODUCTS_OK xctestrun=$(basename "$xctestrun") archive=$archive"

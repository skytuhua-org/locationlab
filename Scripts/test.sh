#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
mkdir -p .build/test-logs
log=".build/test-logs/swift-package-tests.log"
swift --version
set +e
swift test "$@" 2>&1 | tee "$log"
status=${PIPESTATUS[0]}
set -e
if [[ $status -ne 0 ]]; then
  echo "swift test failed with exit status $status; log: $log" >&2
  exit "$status"
fi
python3 Scripts/xctest_log_check.py "$log" --label 'Swift package XCTest'

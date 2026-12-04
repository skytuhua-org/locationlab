#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
swift --version
swift test "$@"

#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
if [[ "$(uname -s)" != Darwin ]]; then echo 'Xcode generation/build requires macOS.' >&2; exit 1; fi
. Scripts/xcodegen-pin.env
pinned_xcodegen=".build/tools/xcodegen/${XCODEGEN_VERSION}/bin/xcodegen"
if [[ -x "$pinned_xcodegen" ]]; then
  xcodegen_bin="$pinned_xcodegen"
elif [[ "${XCODEGEN_ALLOW_SYSTEM:-0}" == 1 ]] && command -v xcodegen >/dev/null; then
  xcodegen_bin="$(command -v xcodegen)"
  echo "WARNING: using unpinned system XcodeGen; run Scripts/install-xcodegen.sh for release reproducibility" >&2
else
  echo 'Install pinned XcodeGen: Scripts/install-xcodegen.sh' >&2
  echo 'Set XCODEGEN_ALLOW_SYSTEM=1 only for non-release local experimentation.' >&2
  exit 1
fi
"$xcodegen_bin" generate --spec project.yml

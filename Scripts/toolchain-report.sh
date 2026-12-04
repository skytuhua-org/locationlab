#!/usr/bin/env bash
# Print redacted local toolchain facts for release evidence. No devices, accounts or signing identities.
set -euo pipefail
cd "$(dirname "$0")/.."

echo '# Toolchain report'
echo "utc_date=$(date -u +%Y-%m-%dT%H:%M:%SZ)"
echo "git_commit=$(git rev-parse HEAD)"
echo "git_branch=$(git branch --show-current)"
echo "macos_product=$(sw_vers -productName) $(sw_vers -productVersion) build $(sw_vers -buildVersion)"
echo "kernel=$(uname -srm)"
echo "xcode_path=$(xcode-select -p)"
xcodebuild -version | sed 's/^/xcode=/'
echo "swift_version=$(swift --version 2>&1 | tr '\n' ' ' | sed 's/  */ /g' | sed 's/ $//')"
. Scripts/xcodegen-pin.env
pinned_xcodegen=".build/tools/xcodegen/${XCODEGEN_VERSION}/bin/xcodegen"
if [[ -x "$pinned_xcodegen" ]]; then
  echo "xcodegen=$("$pinned_xcodegen" --version) pinned=${XCODEGEN_VERSION}"
elif command -v xcodegen >/dev/null 2>&1; then
  echo "xcodegen=$(xcodegen version) unpinned-system"
else
  echo 'xcodegen=NOT INSTALLED'
fi
echo 'ios_sdks='
xcodebuild -showsdks | awk '/iphoneos|iphonesimulator/ {print "  " $0}'
echo 'simulator_runtimes='
xcrun simctl list runtimes | awk '/^-- iOS / || /^iOS / {print "  " $0}'

#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
configuration="${BUILD_CONFIGURATION:-Debug}"
case "$configuration" in Debug|Release) ;; *) echo 'BUILD_CONFIGURATION must be Debug or Release.' >&2; exit 2;; esac
derived_data="${DERIVED_DATA_PATH:-.build/xcode}"
Scripts/generate-xcode.sh
for scheme in LocationLab LocationObserver; do
  xcodebuild -project LocationLab.xcodeproj -scheme "$scheme" -configuration "$configuration" \
    -sdk iphonesimulator -destination 'generic/platform=iOS Simulator' \
    -derivedDataPath "$derived_data" \
    CODE_SIGNING_ALLOWED=NO build
  app_path="${derived_data}/Build/Products/${configuration}-iphonesimulator/${scheme}.app"
  inspect_args=(--project-file project.yml --target "$scheme")
  if [[ "$configuration" == Release ]]; then
    inspect_args+=(--forbid-debug-hooks)
  fi
  python3 Scripts/inspect_ios_artifact.py "$app_path" "${inspect_args[@]}"
done

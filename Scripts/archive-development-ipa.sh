#!/usr/bin/env bash
# Build a development-signed iOS archive and export a local development IPA.
# Requires the operator's Apple team and an Xcode account already configured on the Mac.
set -euo pipefail
cd "$(dirname "$0")/.."

target="${1:-LocationLab}"
team="${DEVELOPMENT_TEAM:-}"
archive_path="${ARCHIVE_PATH:-.build/archives/${target}.xcarchive}"
export_path="${EXPORT_PATH:-.build/ipa-development-${target}}"

usage() {
  cat >&2 <<'USAGE'
Usage: DEVELOPMENT_TEAM=ABCDE12345 Scripts/archive-development-ipa.sh [LocationLab|LocationObserver]

Builds a Release archive for a physical iOS device and exports a development IPA.
The Apple team ID is the 10-character team identifier shown in Xcode's account settings
or the Apple Developer membership page. The target device must be registered to that
team before the development IPA can be installed. Never commit the exported archive,
IPA, provisioning profile, certificate or private key.
USAGE
}

case "$target" in
  LocationLab|LocationObserver) ;;
  *) usage; echo "ERROR: unsupported target '$target'." >&2; exit 2 ;;
esac
if [[ ! "$team" =~ ^[A-Z0-9]{10}$ ]]; then
  usage
  echo 'ERROR: DEVELOPMENT_TEAM must be the 10-character Apple team identifier.' >&2
  exit 2
fi
case "$archive_path" in
  ''|/|*..*) echo 'ERROR: unsafe ARCHIVE_PATH.' >&2; exit 2 ;;
esac
case "$export_path" in
  ''|/|*..*) echo 'ERROR: unsafe EXPORT_PATH.' >&2; exit 2 ;;
esac
if [[ -e "$archive_path" ]]; then
  echo "ERROR: archive path already exists: $archive_path" >&2
  echo 'Move or remove it explicitly, or choose ARCHIVE_PATH. Refusing to overwrite.' >&2
  exit 1
fi
if [[ -n "$(find "$export_path" -mindepth 1 -maxdepth 1 -print -quit 2>/dev/null || true)" ]]; then
  echo "ERROR: export path is not empty: $export_path" >&2
  echo 'Move or empty it explicitly, or choose EXPORT_PATH. Refusing to overwrite.' >&2
  exit 1
fi

Scripts/install-xcodegen.sh
Scripts/generate-xcode.sh
mkdir -p "$(dirname "$archive_path")" "$export_path" .build/export-options

xcodebuild archive \
  -project LocationLab.xcodeproj \
  -scheme "$target" \
  -destination 'generic/platform=iOS' \
  -configuration Release \
  -archivePath "$archive_path" \
  -allowProvisioningUpdates \
  CODE_SIGN_STYLE=Automatic \
  DEVELOPMENT_TEAM="$team"

export_plist=".build/export-options/${target}-development.plist"
cat > "$export_plist" <<PLIST
<?xml version="1.0" encoding="UTF-8"?>
<!DOCTYPE plist PUBLIC "-//Apple//DTD PLIST 1.0//EN" "http://www.apple.com/DTDs/PropertyList-1.0.dtd">
<plist version="1.0">
<dict>
  <key>method</key><string>development</string>
  <key>teamID</key><string>${team}</string>
  <key>signingStyle</key><string>automatic</string>
  <key>compileBitcode</key><false/>
  <key>stripSwiftSymbols</key><true/>
  <key>destination</key><string>export</string>
</dict>
</plist>
PLIST

xcodebuild -exportArchive \
  -archivePath "$archive_path" \
  -exportPath "$export_path" \
  -exportOptionsPlist "$export_plist" \
  -allowProvisioningUpdates

app_path="$archive_path/Products/Applications/${target}.app"
python3 Scripts/inspect_ios_artifact.py \
  "$app_path" \
  --project-file project.yml \
  --target "$target" \
  --forbid-debug-hooks

ipa_path="$(find "$export_path" -mindepth 1 -maxdepth 1 -name '*.ipa' -print -quit)"
if [[ -z "$ipa_path" ]]; then
  echo "ERROR: export completed without an IPA in $export_path" >&2
  exit 1
fi
printf 'DEVELOPMENT_IPA_READY %s\n' "$ipa_path"
printf 'ARCHIVE %s\n' "$archive_path"
printf 'This is a development IPA only. Install it through Apple-authorized tooling on a registered, authorized device.\n'

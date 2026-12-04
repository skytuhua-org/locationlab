#!/usr/bin/env bash
# Install the exact pinned XcodeGen release used for reproducible project generation.
set -euo pipefail
cd "$(dirname "$0")/.."

. Scripts/xcodegen-pin.env
version="$XCODEGEN_VERSION"
sha256="$XCODEGEN_ZIP_SHA256"
url="https://github.com/yonaskolb/XcodeGen/releases/download/${version}/xcodegen.zip"
root=".build/tools/xcodegen"
dest="${root}/${version}"

if [[ -x "${dest}/bin/xcodegen" && -d "${dest}/share/xcodegen" ]]; then
  if [[ "$("${dest}/bin/xcodegen" --version 2>/dev/null)" == "Version: ${version}" ]]; then
    echo "XCODEGEN_INSTALL_OK version=${version} path=${dest}/bin/xcodegen cached=1"
    exit 0
  fi
  echo "Cached XcodeGen at ${dest} is invalid; remove .build/tools and retry." >&2
  exit 1
fi

tmp="$(mktemp -d "${TMPDIR:-/tmp}/locationlab-xcodegen.XXXXXX")"
trap 'rm -rf "$tmp"' EXIT
curl -fL --retry 2 --connect-timeout 20 -o "$tmp/xcodegen.zip" "$url"
printf '%s  %s\n' "$sha256" "$tmp/xcodegen.zip" | shasum -a 256 -c -
unzip -q "$tmp/xcodegen.zip" -d "$tmp/unpacked"
[[ -x "$tmp/unpacked/xcodegen/bin/xcodegen" ]] || { echo 'Pinned XcodeGen archive missing executable.' >&2; exit 1; }
[[ -d "$tmp/unpacked/xcodegen/share/xcodegen" ]] || { echo 'Pinned XcodeGen archive missing resources.' >&2; exit 1; }
mkdir -p "$root"
rm -rf "$dest"
mv "$tmp/unpacked/xcodegen" "$dest"
actual="$("${dest}/bin/xcodegen" --version 2>/dev/null || true)"
[[ "$actual" == "Version: ${version}" ]] || { echo "Pinned XcodeGen did not report ${version}: ${actual}" >&2; exit 1; }
echo "XCODEGEN_INSTALL_OK version=${version} path=${dest}/bin/xcodegen sha256=${sha256}"

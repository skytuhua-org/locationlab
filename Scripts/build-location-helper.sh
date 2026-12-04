#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."

cargo_bin="${CARGO:-}"
if [[ -z "$cargo_bin" ]]; then
  if command -v cargo >/dev/null 2>&1; then
    cargo_bin="$(command -v cargo)"
  elif [[ -x "$HOME/.cargo/bin/cargo" ]]; then
    cargo_bin="$HOME/.cargo/bin/cargo"
  else
    echo 'cargo not found; install a pinned Rust toolchain before building the physical validation helper.' >&2
    exit 2
  fi
fi

(
  cd tools/location-helper
  "$cargo_bin" build --release --locked
)

binary="tools/location-helper/target/release/locationlab-location-helper"
if [[ ! -x "$binary" ]]; then
  echo "expected helper binary missing: $binary" >&2
  exit 1
fi
shasum -a 256 "$binary"
echo "LOCATION_HELPER_BUILD_OK $binary"

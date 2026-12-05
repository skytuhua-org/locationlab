#!/usr/bin/env bash
set -euo pipefail
umask 077

repo_root="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$repo_root"

if [[ "$(uname -s)" != Darwin ]]; then
  echo 'wireless relay setup requires macOS' >&2
  exit 2
fi
for command_name in xcrun python3 swift; do
  if ! command -v "$command_name" >/dev/null 2>&1; then
    echo "missing required command: $command_name" >&2
    exit 1
  fi
done

config_dir="$HOME/Library/Application Support/LocationLab"
mkdir -p "$config_dir"
chmod 700 "$config_dir"
pairing_file="$config_dir/lockdown-pairing.plist"
token_file="$config_dir/host-relay-token"
port=64028
bundle_id="${LOCATIONLAB_BUNDLE_ID:-org.skytuhua.locationlab}"

swift build -c release --product locationlab-host
Scripts/build-location-helper.sh

devicectl_json="$(mktemp "${TMPDIR:-/tmp}/locationlab-devicectl.XXXXXX")"
trap 'rm -f "$devicectl_json"' EXIT
device_list="$(xcrun devicectl list devices --json-output "$devicectl_json" >/dev/null 2>&1 && cat "$devicectl_json")" || {
  echo 'Could not list paired devices with devicectl.' >&2
  exit 1
}
device_identifier="$(
  printf '%s' "$device_list" | python3 -c '
import json
import sys

try:
    root = json.load(sys.stdin)
except Exception:
    sys.exit(2)
if isinstance(root, dict):
    root = root.get("result", root)
records = root.get("devices", []) if isinstance(root, dict) else []
matches = set()
for record in records if isinstance(records, list) else []:
    if not isinstance(record, dict):
        continue
    properties = record.get("deviceProperties") or {}
    hardware = record.get("hardwareProperties") or {}
    platform = str(record.get("platform") or hardware.get("platform") or "").lower()
    product = str(properties.get("productType") or hardware.get("productType") or "")
    device_type = str(hardware.get("deviceType") or properties.get("deviceType") or "")
    name = str(properties.get("name") or record.get("name") or "")
    if platform not in ("ios", "iphoneos"):
        continue
    if not (product.startswith("iPhone") or device_type.lower() == "iphone" or "iphone" in name.lower()):
        continue
    reality = str(hardware.get("reality") or "").lower()
    if reality and reality not in ("physical", "device"):
        continue
    connection = record.get("connectionProperties") or {}
    if str(connection.get("pairingState") or "").lower() != "paired":
        continue
    identifier = record.get("identifier") or record.get("deviceIdentifier") or properties.get("udid")
    if isinstance(identifier, str) and identifier:
        matches.add(identifier)
if len(matches) != 1:
    sys.exit(2)
print(matches.pop())
'
)" || {
  echo 'Exactly one paired iPhone must be visible in devicectl; use a cable only if devicectl cannot see it.' >&2
  exit 1
}

device_details="$(xcrun devicectl device info details --device "$device_identifier" --json-output "$devicectl_json" >/dev/null 2>&1 && cat "$devicectl_json")" || {
  echo 'Could not read paired-device details with devicectl.' >&2
  exit 1
}
pair_record_id="$(
  printf '%s' "$device_details" | python3 -c '
import json
import sys

try:
    root = json.load(sys.stdin)
except Exception:
    sys.exit(2)
values = set()
def visit(value):
    if isinstance(value, dict):
        for key, child in value.items():
            if key.lower() == "udid" and isinstance(child, str) and child:
                values.add(child)
            visit(child)
    elif isinstance(value, list):
        for child in value:
            visit(child)
visit(root)
if len(values) != 1:
    sys.exit(2)
print(values.pop())
'
)" || {
  echo 'Could not identify the paired iPhone record.' >&2
  exit 1
}

PAIR_RECORD_ID="$pair_record_id" PAIRING_FILE="$pairing_file" python3 - <<'PY'
import os
import plistlib
import socket
import struct
import sys

def receive_exact(connection, count):
    chunks = bytearray()
    while len(chunks) < count:
        chunk = connection.recv(count - len(chunks))
        if not chunk:
            raise OSError("connection closed")
        chunks.extend(chunk)
    return bytes(chunks)

try:
    payload = plistlib.dumps({
        "MessageType": "ReadPairRecord",
        "PairRecordID": os.environ["PAIR_RECORD_ID"],
        "ProgName": "LocationLab",
        "ClientVersionString": "LocationLab",
    })
    with socket.socket(socket.AF_UNIX, socket.SOCK_STREAM) as connection:
        connection.settimeout(10)
        connection.connect("/var/run/usbmuxd")
        connection.sendall(struct.pack("<IIII", 16 + len(payload), 1, 8, 1) + payload)
        length, version, message_type, _ = struct.unpack("<IIII", receive_exact(connection, 16))
        if version != 1 or message_type != 8 or length < 16 or length > 1_048_576:
            raise ValueError("invalid usbmuxd response")
        response = plistlib.loads(receive_exact(connection, length - 16))
    if response.get("MessageType") != "ReadPairRecord":
        raise ValueError("unexpected usbmuxd response")
    if response.get("Result") not in (None, "Success") or response.get("Number") not in (None, 0):
        raise ValueError("pair record unavailable")
    record = response.get("PairRecordData")
    if not isinstance(record, bytes) or not record or len(record) > 1_048_576:
        raise ValueError("invalid pair record")
    descriptor = os.open(os.environ["PAIRING_FILE"], os.O_WRONLY | os.O_CREAT | os.O_TRUNC, 0o600)
    with os.fdopen(descriptor, "wb") as output:
        os.fchmod(output.fileno(), 0o600)
        output.write(record)
        output.flush()
        os.fsync(output.fileno())
except Exception:
    print("Could not read the paired iPhone record from usbmuxd.", file=sys.stderr)
    sys.exit(1)
PY
chmod 600 "$pairing_file"

MODE=wifi Scripts/install-host-relay-agent.sh "$port"
token="$(<"$token_file")"
if ! [[ "$token" =~ ^[[:alnum:]-]{16,256}$ ]]; then
  echo 'The relay token file is invalid.' >&2
  exit 1
fi

provision_dir="$(mktemp -d "${TMPDIR:-/tmp}/locationlab-wireless.XXXXXX")"
provision_file="$provision_dir/relay-provision.json"
cleanup_provision() {
  rm -f "$provision_file" "$devicectl_json"
  rmdir "$provision_dir" 2>/dev/null || true
}
trap cleanup_provision EXIT
TOKEN="$token" PORT="$port" python3 - "$provision_file" <<'PY'
import json
import os
import sys

with open(sys.argv[1], "w", encoding="utf-8") as output:
    json.dump({"token": os.environ["TOKEN"], "port": int(os.environ["PORT"])}, output)
    output.write("\n")
    output.flush()
    os.fsync(output.fileno())
os.chmod(sys.argv[1], 0o600)
PY
chmod 600 "$provision_file"

if ! xcrun devicectl device copy to \
  --device "$device_identifier" \
  --domain-type appDataContainer \
  --domain-identifier "$bundle_id" \
  --source "$provision_file" \
  --destination "Library/Application Support/LocationLab/relay-provision.json" \
  >/dev/null 2>&1; then
  echo 'Could not provision LocationLab. Confirm the app is installed and retry setup.' >&2
  exit 1
fi

rm -f "$provision_file"
rmdir "$provision_dir"
rm -f "$devicectl_json"
trap - EXIT
echo 'Wireless host relay setup complete.'

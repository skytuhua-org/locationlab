#!/usr/bin/env bash
# Static and self-test validation for release-engineering helpers.
set -euo pipefail
cd "$(dirname "$0")/.."

for script in Scripts/*.sh; do
  bash -n "$script"
done
python3 -m py_compile \
  Scripts/xctest_log_check.py \
  Scripts/simulator.py \
  Scripts/inspect_ios_artifact.py
python3 Scripts/xctest_log_check.py --self-test
python3 Scripts/simulator.py --self-test
python3 Scripts/inspect_ios_artifact.py --self-test
python3 Scripts/inspect_ios_artifact.py --check-project project.yml

secret_like_files="$(git ls-files | grep -E '(^|/)(.*\.(p12|p8|mobileprovision|key|pairing|pairingfile)|.*pairing-record.*)$' || true)"
if [[ -n "$secret_like_files" ]]; then
  echo 'ERROR: tracked signing, key or pairing-material filenames detected:' >&2
  echo "$secret_like_files" >&2
  exit 1
fi

python3 - <<'PY2'
import re
from pathlib import Path
workflow = Path('.github/workflows/ci.yml').read_text()
source = Path('AppUITests/LocationLabUITests.swift').read_text()
tests = sorted(set(re.findall(r'^    func (test[A-Za-z0-9_]+)\(', source, re.M)))
missing = [name for name in tests if name not in workflow]
if missing:
    raise SystemExit('ERROR: UI tests missing from CI shards: ' + ', '.join(missing))
print(f'CI_UI_SHARD_COVERAGE_OK count={len(tests)}')
PY2

echo 'RELEASE_SCRIPT_VALIDATION_OK'

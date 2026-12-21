#!/bin/bash
set -euo pipefail
cd "$(dirname "$0")/.."
case "${ANDROID_SERIAL:?Select lab emulator}" in emulator-*) ;; *) exit 2 ;; esac
adb="$ANDROID_HOME/platform-tools/adb"
test "$("$adb" -s "$ANDROID_SERIAL" emu avd name | head -1 | tr -d '\r')" = AnimeVault_API37
mkdir -p .verification
dir=$(mktemp -d .verification/coil-run.XXXXXXXX)
echo "$dir"
run() {
    "$adb" -s "$ANDROID_SERIAL" shell am instrument -w -e class \
      "pl.jankonkol.animevault.$1" pl.jankonkol.animevault.lab.test/android.test.InstrumentationTestRunner |tee "$dir/$2.log"
    grep -q '^OK (1 test)' "$dir/$2.log"
}
run OfflineCoversTest#testSeed seed
for i in 1 2 3; do run CoverFramesTest#testScroll "frames$i"; done
run OfflineCoversTest#testReopen reopen
python3 - "$dir" "${1:-}" <<'PY'
from pathlib import Path
from statistics import median
import re,sys
def sample(path):
    values=[int(re.search(r'p95_ns=(\d+)',f.read_text())[1]) for f in Path(path).glob('frames*.log')]
    assert len(values)==3 and min(values)>0
    print(values,median(values))
    return median(values)
v=sample(sys.argv[1])
if sys.argv[2]:
    ratio=v/sample(sys.argv[2])
    print("relative p95",ratio)
    assert ratio<=1.05
PY

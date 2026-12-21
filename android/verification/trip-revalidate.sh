#!/bin/bash
set -euo pipefail
cd "$(dirname "$0")/.."
: "${ANDROID_SERIAL:?Select an isolated AnimeVault emulator}"
: "${ANDROID_HOME:?Set the Android SDK path}"
[[ "$ANDROID_SERIAL" =~ ^emulator-[0-9]+$ ]]
adb=("$ANDROID_HOME/platform-tools/adb" -s "$ANDROID_SERIAL")
avd=$("${adb[@]}" emu avd name | tr -d '\r' | sed -n '1p')
api=$("${adb[@]}" shell getprop ro.build.version.sdk | tr -d '\r')
case "$avd:$api" in
    AnimeVault_API26:26|AnimeVault_API37:37) ;;
    *) echo "Unexpected AVD or SDK" >&2; exit 2 ;;
esac
test "$("${adb[@]}" shell getprop sys.boot_completed | tr -d '\r')" = 1
mkdir -p .verification
log=$(mktemp ".verification/trip43.$api.XXXXXXXX")
echo "$log"
# Never write raw instrumentation output to the receipt.
python3 - "$api" "${adb[@]}" <<'PY' | tee "$log"
import re
import subprocess
import sys
import uuid

api, *adb = sys.argv[1:]
schema = re.compile(
    r"trip43 run=([0-9a-f-]{36}) api=(26|37) rows=1000 initialUnknown=200 selected=120 "
    r"changes=2 cancelled=1 downloads=120 confirmed=120 unverified=80 healthyDownloads=0 "
    r"cellularDownloads=0 budgetViolations=0 protectedFailures=3 offlineHits=1000 "
    r"cap=16777216 peak=([0-9]+) checks=([0-9]+)"
)

def require(condition):
    if not condition:
        sys.exit(f"FAIL API {api}")

try:
    result = subprocess.run(adb + [
        "shell", "am", "instrument", "-w", "-e", "class",
        "pl.jankonkol.animevault.TripRevalidationTest#testRevalidateSelected",
        "pl.jankonkol.animevault.lab.test/android.test.InstrumentationTestRunner",
    ], capture_output=True, timeout=360)
except subprocess.TimeoutExpired:
    sys.exit(f"TIMEOUT API {api}")
lines = result.stdout.decode("utf-8", "replace").splitlines()
if "OK (1 test)" not in lines:
    print(re.findall(r"Trip\w+\.kt:\d+|\w+(?:Exception|Error)\b", "\n".join(lines))[:10], file=sys.stderr)
require(result.returncode == 0 and lines.count("OK (1 test)") == 1)
receipts = [line[line.index("trip43 run="):] for line in lines if "trip43 run=" in line]
require(len(receipts) == 1)
match = schema.fullmatch(receipts[0])
require(match is not None)
nonce, observed, peak, checks = match.groups()
require(str(uuid.UUID(nonce, version=4)) == nonce and observed == api)
require(0 < int(peak) <= 16777216 and int(checks) >= 2000)
print(receipts[0])
print(f"PASS API {api} controlled network transitions, real disk cache")
PY
echo "Acceptance requires separate runs on both API 26 and API 37."

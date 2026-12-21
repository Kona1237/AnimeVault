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
log=$(mktemp ".verification/trip40.$api.XXXXXXXX")
echo "$log"
# Instrumentation returns after each checkpoint. Require a fresh PID, the
# same nonce and exact counters. Keep unfiltered device output off disk.
python3 - "$api" "${adb[@]}" <<'PY' | tee "$log"
import re
import subprocess
import sys
import uuid

api, *adb = sys.argv[1:]
run = None
pids = set()
schema = re.compile(
    r"trip40 run=([0-9a-f-]{36}) api=(26|37) phase=([123]) pid=([1-9][0-9]*) rows=1000 "
    r"lostMetadata=1000 substitutions=50 detected=([0-9]+) repaired=([0-9]+) "
    r"healthyDownloads=0 budgetViolations=0 libraryChanges=0 cap=16777216 "
    r"peak=([0-9]+) checks=([0-9]+) offlineHits=([0-9]+) unknown=([0-9]+)"
)
steps = [
    ("testSeed", (0, 0, 0, 0)),
    ("testResume", (50, 20, 0, 0)),
    ("testFinish", (30, 50, 1000, 1000)),
]
for phase, (method, counts) in enumerate(steps, 1):
    def require(ok):
        if not ok:
            sys.exit(f"FAIL API {api} phase {phase}")

    try:
        result = subprocess.run(adb + [
            "shell", "am", "instrument", "-w", "-e", "class",
            "pl.jankonkol.animevault.TripManifestTest#" + method,
            "pl.jankonkol.animevault.lab.test/android.test.InstrumentationTestRunner",
        ], capture_output=True, timeout=360)
    except subprocess.TimeoutExpired:
        sys.exit(f"TIMEOUT API {api} phase {phase}")
    lines = result.stdout.decode("utf-8", "replace").splitlines()
    require(result.returncode == 0 and lines.count("OK (1 test)") == 1)
    receipts = [line[line.index("trip40 run="):] for line in lines if "trip40 run=" in line]
    require(len(receipts) == 1)
    match = schema.fullmatch(receipts[0])
    require(match is not None)
    nonce, observed, step, pid, detected, fixed, peak, checks, hits, unknown = match.groups()
    if not run:
        run = nonce
        require(str(uuid.UUID(run, version=4)) == run)
    require(nonce == run and observed == api and int(step) == phase and pid not in pids)
    require(tuple(map(int, (detected, fixed, hits, unknown))) == counts)
    require(0 < int(peak) <= 16777216 and int(checks) >= 1000)
    pids.add(pid)
    print(receipts[0], flush=True)
print(f"PASS API {api} processes=3 interruptions=2 detected=50/50 repaired=50/50 dualLossUnknown=1000/1000")
PY
echo "Acceptance requires separate runs on both API 26 and API 37."

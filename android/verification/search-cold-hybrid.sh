#!/bin/bash
set -euo pipefail
cd "$(dirname "$0")/.."
: "${ANDROID_SERIAL:?Select the isolated AnimeVault_API37 emulator}"
[[ "$ANDROID_SERIAL" =~ ^emulator-[0-9]+$ ]]
adb="$ANDROID_HOME/platform-tools/adb"
device() { "$adb" -s "$ANDROID_SERIAL" "$@"; }
test "$(device emu avd name | tr -d '\r' | sed -n '1p')" = AnimeVault_API37
test "$(device shell getprop ro.build.version.sdk | tr -d '\r')" = 37
mkdir -p .verification
out=$(mktemp -d .verification/search-cold-hybrid.XXXXXXXX)
echo "$out"
git rev-parse HEAD > "$out/revision"
base=app/src/main/java/pl/jankonkol/animevault
shasum -a 256 "$base"/data/{LibrarySearchEngine,TitleFts,Ratings,TitleLanguage}.kt \
    "$base"/ui/{AnimeVaultScreen,LibraryScreen,LibraryFilterSheet,Granite}.kt \
    app/src/test/java/pl/jankonkol/animevault/{ColdHybridSearchTest,SearchTypingTest}.kt \
    app/src/labTest/java/{ColdHybridSearchLabTest,SearchTypingLabTest}.kt \
    ../rust/animevault_core/android/src/hybrid.rs verification/search-cold-hybrid.sh > "$out/sources.sha256"
installed_hashes() {
    local package apk hash
    for package in pl.jankonkol.animevault.lab pl.jankonkol.animevault.lab.test; do
        apk=$(device shell pm path "$package" | tr -d '\r' | sed -n 's/^package://p')
        [[ "$apk" =~ ^/data/app/[a-zA-Z0-9_./~+=-]+/base\.apk$ ]]
        hash=$(device shell sha256sum "$apk" | awk '{print $1}')
        [[ "$hash" =~ ^[0-9a-f]{64}$ ]]
        printf '%s  %s\n' "$hash" "$package"
    done
}
installed_hashes > "$out/installed.sha256"

python3 -B - "$adb" "$out" <<'PY'
import json, os, re, subprocess, sys
from pathlib import Path

def require(condition, label):
    if not condition:
        raise SystemExit("invalid cold search receipt: " + label)

def validate(log):
    require(len(re.findall(r"^OK \(1 test\)\s*$", log, re.M)) == 1, "instrumentation")
    summary = re.findall(r"coldHybrid=PASS run=([0-9a-f-]{36}) api=37 records=30000 starts=30 "
                         r"pl=100 en=100 ja=100 mode=fts stale=0 top10=300/300 p95Ns=(\d+)\s*$", log, re.M)
    require(len(summary) == 1, "summary")
    run, reported = summary[0]
    batches = re.findall(r"coldSample run=([0-9a-f-]{36}) batch=(\d+) firstNs=(\d+) finalNs=([0-9,]+)\s*$", log, re.M)
    require(len(batches) == 30, "start count")
    records = []
    for i, (session, batch, first, values) in enumerate(batches):
        require(run == session and int(batch) == i, "run or order")
        times = list(map(int, values.split(",")))
        require(int(first) > 0 and len(times) == 10 and min(times) > 0, "missing response")
        records.append(dict(run=run, batch=i, firstNs=int(first), finalNs=times))
    p95 = sorted(row["firstNs"] for row in records)[28]
    require(p95 == int(reported) and p95 <= 500_000_000, "p95")
    return records, p95

out = Path(sys.argv[2])
runner = "pl.jankonkol.animevault.lab.test/android.test.InstrumentationTestRunner"
case = "pl.jankonkol.animevault.ColdHybridSearchLabTest"
path = out / "instrumentation.log"
with path.open("x") as stream:
    subprocess.run([sys.argv[1], "-s", os.environ["ANDROID_SERIAL"], "shell", "am",
                    "instrument", "-w", "-e", "class", case, runner],
                   stdout=stream, stderr=subprocess.STDOUT, timeout=1260, check=True)
records, p95 = validate(path.read_text())
with (out / "timings.jsonl").open("x") as stream:
    for row in records:
        print(json.dumps(row), file=stream)
print("starts=30 mode=fts top10=300/300 stale=0 firstP95Ms=%.3f" % (p95 / 1e6))
PY
installed_hashes > "$out/after.sha256"
cmp "$out/installed.sha256" "$out/after.sha256"
shasum -a 256 -c "$out/sources.sha256" > "$out/verified.log"
echo "coldHybrid=PASS"

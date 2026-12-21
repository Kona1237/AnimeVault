#!/bin/bash
set -euo pipefail
cd "$(dirname "$0")/.."
: "${ANDROID_SERIAL:?Select the isolated AnimeVault_API37 emulator}"
[[ "$ANDROID_SERIAL" =~ ^emulator-[0-9]+$ ]]
adb="$ANDROID_HOME/platform-tools/adb"
device() { "$adb" -s "$ANDROID_SERIAL" "$@"; }
test "$(device emu avd name | tr -d '\r' | sed -n '1p')" = AnimeVault_API37
test "$(device shell getprop ro.build.version.sdk | tr -d '\r')" = 37
abi=$(device shell getprop ro.product.cpu.abi | tr -d '\r')
mkdir -p .verification
out=$(mktemp -d .verification/search-typing.XXXXXXXX)
echo "$out"
git rev-parse HEAD > "$out/revision"
base=app/src/main/java/pl/jankonkol/animevault
shasum -a 256 "$base"/data/{LibrarySearchEngine,TitleFts,Ratings,TitleLanguage}.kt \
    "$base"/ui/{AnimeVaultScreen,LibraryScreen,LibraryFilterSheet}.kt \
    app/src/test/java/pl/jankonkol/animevault/SearchTypingTest.kt \
    app/src/labTest/java/{SearchGenerationTest,SearchTypingLabTest}.kt \
    verification/search-typing.sh > "$out/sources.sha256"
export CARGO_NET_OFFLINE=true
./gradlew --offline --max-workers=2 -PavLab=true -PanimeVaultAbi="$abi" \
    :app:testDebugUnitTest --tests '*SearchTypingTest' --tests '*LibrarySearchEngineTest' \
    --tests '*HybridFallbackTest' :app:assembleDebug :app:assembleDebugAndroidTest \
    > "$out/build.log" 2>&1
for apk in app/build/outputs/apk/{debug/app-debug,androidTest/debug/app-debug-androidTest}.apk; do
    shasum -a 256 "$apk" >> "$out/apks.sha256"
    device install -r "$apk"
done

python3 -B - "$adb" "$out" <<'PY'
import json, os, re, subprocess, sys
from pathlib import Path

out = Path(sys.argv[2])
runner = "pl.jankonkol.animevault.lab.test/android.test.InstrumentationTestRunner"
for case in ("SearchGenerationTest", "SearchTypingLabTest"):
    path = out / (case + ".log")
    with path.open("x") as stream:
        subprocess.run([sys.argv[1], "-s", os.environ["ANDROID_SERIAL"], "shell", "am",
                        "instrument", "-w", "-e", "class", "pl.jankonkol.animevault." + case, runner],
                       stdout=stream, stderr=subprocess.STDOUT, timeout=360, check=True)
    log = path.read_text()
    if len(re.findall(r"^OK \(1 test\)\s*$", log, re.M)) != 1:
        raise SystemExit("instrumentation failed: " + case)

def require(condition, label):
    if not condition:
        raise SystemExit("invalid typing receipt: " + label)

summary = re.findall(r"typing=PASS run=([0-9a-f-]{36}) api=37 records=30000 pl=100 en=100 ja=100 "
                     r"filters=100 generations=100 stale=0 top10=300/300 debounceMs=120 p95Ns=(\d+)\s*$",
                     log, re.M)
require(len(summary) == 1, "summary")
run, reported = summary[0]
batches = re.findall(r"typingSamples run=([0-9a-f-]{36}) batch=(\d+) ns=([0-9,]+)\s*$", log, re.M)
require(len(batches) == 12, "batch count")
samples = []
for i, (session, batch, values) in enumerate(batches):
    require(session == run and int(batch) == i, "run or order")
    times = list(map(int, values.split(",")))
    require(len(times) == 25 and min(times) >= 120_000_000, "count or debounce")
    samples.extend(times)
p95 = sorted(samples)[(len(samples) * 95 + 99) // 100 - 1]
require(p95 == int(reported) and p95 <= 250_000_000, "p95")
with (out / "timings.jsonl").open("x") as stream:
    for n, elapsed in enumerate(samples):
        print(json.dumps(dict(run=run, sequence=n, elapsedNs=elapsed)), file=stream)
print("typing=PASS sequences=300 top10=300/300 stale=0 p95Ms=%.3f" % (p95 / 1e6))
PY
shasum -a 256 -c "$out/sources.sha256" > "$out/verified.log"

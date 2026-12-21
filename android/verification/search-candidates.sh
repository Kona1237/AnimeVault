#!/bin/bash
set -euo pipefail
cd "$(dirname "$0")/.."
: "${ANDROID_SERIAL:?Select an isolated AnimeVault emulator}"
case "$ANDROID_SERIAL" in emulator-*) ;; *) exit 2 ;; esac
adb="$ANDROID_HOME/platform-tools/adb"
test "$("$adb" -s "$ANDROID_SERIAL" emu avd name | head -1 | tr -d '\r')" = AnimeVault_API37
(
    cd .verification/granite/mini
    shasum -a 256 -c <<'HASH'
66fc00f5f29afcaff34092e1bdd20008ca3918265a82fb9695a551e510cc4ebc  model_quantized.onnx
b60b6b43406a48bf3638526314f3d232d97058bc93472ff2de930d43686fa441  tokenizer.json
HASH
)
abi=$("$adb" -s "$ANDROID_SERIAL" shell getprop ro.product.cpu.abi | tr -d '\r')
out=$(mktemp -d .verification/granite/candidates.XXXXXXXX)
echo "$out"
git rev-parse HEAD > "$out/revision"
shasum -a 256 ../rust/animevault_core/android/src/{semantic_index,index_jni}.rs \
    app/src/main/java/pl/jankonkol/animevault/ui/{Granite,Discovery}.kt \
    app/src/labTest/java/{LongSynopsisTest,LongStories}.kt verification/search-candidates.sh > "$out/sources.sha256"
export CARGO_NET_OFFLINE=true
./gradlew --offline --max-workers=2 -PavLab=true -PgraniteFixture=true -PminiFixture=true \
    -Pe5Fixture=false -PanimeVaultAbi="$abi" :app:assembleDebug :app:assembleDebugAndroidTest \
    > "$out/build.log" 2>&1
for apk in app/build/outputs/apk/{debug/app-debug,androidTest/debug/app-debug-androidTest}.apk; do
    shasum -a 256 "$apk" >> "$out/apks.sha256"
    "$adb" -s "$ANDROID_SERIAL" install -r "$apk"
done

# One run. Both legs share the ONNX output and the serialized filtered pool.
python3 -B - "$adb" "$out" <<'BENCH'
import json, os, re, subprocess, sys
from pathlib import Path

out = Path(sys.argv[2])
case = "pl.jankonkol.animevault.LongSynopsisTest#testCandidates"
runner = "pl.jankonkol.animevault.lab.test/android.test.InstrumentationTestRunner"
log_path = out / "instrument.log"
with log_path.open("x") as stream:
    subprocess.run([sys.argv[1], "-s", os.environ["ANDROID_SERIAL"], "shell", "am",
                    "instrument", "-w", "-e", "class", case, runner],
                   stdout=stream, stderr=subprocess.STDOUT, timeout=7200, check=True)
log = log_path.read_text()


def require(ok, message):
    if not ok:
        raise SystemExit("INVALID keep exact: " + message)


require(len(re.findall(r"^OK \(1 test\)\s*$", log, re.M)) == 1, "instrumentation")
headers = re.findall(r"run=([0-9a-f-]{36}) library=30000 pool=29000 aliases=(\d+)/1000 outside=(\d+)", log)
require(len(headers) == 1, "missing or repeated header")
run, aliases, outside = headers[0]
rows = re.findall(r"run=([0-9a-f-]{36}) pair=(\d+) lang=(PL|EN|JA) first=(exact|candidate) "
                  r"hits=(\d+) rustNs=(\d+),(\d+) jniNs=(\d+),(\d+)", log)
require(len(rows) == 300, "pair count")
by_lang = [0, 0, 0]
times = [[], [], [], []]
for n, (uid, number, lang, first, hits, *values) in enumerate(rows):
    require(uid == run and int(number) == n and lang == ("PL","EN","JA")[n%3]
            and first == ("exact","candidate")[n%2], "pair order or identity")
    require(0 <= int(hits) <= 10, "overlap")
    by_lang[n%3] += int(hits)
    a, b, c, d = map(int, values)
    require(0 < a <= c and 0 < b <= d, "timing")
    for samples, value in zip(times, (a, b, c, d)):
        samples.append(value)

a, b, c, d = (sorted(samples)[284] for samples in times)
hits = sum(by_lang)
summary = re.findall(r"run=([0-9a-f-]{36}) hits=(\d+)/3000 byLang=([\d,]+) rustP95Ns=(\d+),(\d+) "
                     r"jniP95Ns=(\d+),(\d+) aliases=(\d+)/1000 outside=(\d+) decision=(\w+)", log)
require(len(summary) == 1, "missing or repeated decision")
excluded = int(summary[0][-2])
require(excluded >= int(outside) and int(aliases) <= 1000, "filter or alias count")
passed = hits >= 2970 and 5*b <= 4*a and 5*d <= 4*c and int(aliases) == 1000 and not excluded
decision = "ELIGIBLE" if passed else "KEEP_EXACT"
require(summary[0] == (run, str(hits), ",".join(map(str, by_lang)), str(a), str(b),
                       str(c), str(d), aliases, str(excluded), decision), "inconsistent measurements")
receipt = dict(run=run, library=30000, pool=29000, pairs=300, warmups=12, model="MiniLM",
               hitsByLanguage=dict(zip(("PL","EN","JA"), by_lang)), recallAt10=hits/3000,
               rustP95Ns=dict(exact=a, candidate=b), jniP95Ns=dict(exact=c, candidate=d),
               aliases=int(aliases), outside=excluded, decision=decision)
line = json.dumps(receipt, sort_keys=True)
(out / "receipt.json").write_text(line + "\n")
print(line)
sys.exit(0 if passed else 3)
BENCH

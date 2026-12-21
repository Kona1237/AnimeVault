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
out=$(mktemp -d .verification/granite/recovery.XXXXXXXX)
echo "$out"
export CARGO_NET_OFFLINE=true
./gradlew --offline --max-workers=2 -PavLab=true -PgraniteFixture=true -PminiFixture=true \
    -Pe5Fixture=false -PanimeVaultAbi="$abi" :app:assembleDebug :app:assembleDebugAndroidTest \
    > "$out/build.log" 2>&1
for apk in app/build/outputs/apk/{debug/app-debug,androidTest/debug/app-debug-androidTest}.apk; do
    shasum -a 256 "$apk" >> "$out/apks.sha256"
    "$adb" -s "$ANDROID_SERIAL" install -r "$apk"
done

python3 -B - "$adb" "$out" <<'RECOVERY'
import os, re, subprocess, sys, time, uuid
from pathlib import Path

adb = [sys.argv[1], "-s", os.environ["ANDROID_SERIAL"], "shell"]
out = Path(sys.argv[2])
pkg = "pl.jankonkol.animevault.lab"
case = "pl.jankonkol.animevault.LongSynopsisTest#testRecovery"
runner = pkg + ".test/android.test.InstrumentationTestRunner"
run = str(uuid.uuid4())
deadline = time.monotonic() + 7200
pids = set()


def require(ok, message):
    if not ok:
        raise SystemExit(f"FAIL phase={phase} {message}")


def marker(pattern):
    found = re.findall("run=" + re.escape(run) + " " + pattern + r" pid=(\d+)\b", log)
    require(len(found) == 1, "missing or repeated checkpoint")
    return int(found[0])


for phase in range(7):
    arm = f"run-as {pkg} sh -c 'mkdir -p cache && echo {run} {phase} > cache/index-recovery.request'"
    subprocess.run(adb + [arm], check=True, timeout=15)
    path = out / f"phase-{phase}.log"
    with path.open("x") as stream:
        result = subprocess.run(adb + ["am", "instrument", "-w", "-e", "class", case, runner],
                                stdout=stream, stderr=subprocess.STDOUT,
                                timeout=max(1, deadline-time.monotonic()))
    log = path.read_text()
    if phase == 0:
        pid = marker("seed=30000 changes=1000")
    else:
        if phase > 1:
            resumed = marker(f"recovered={(phase-1)*128} stale=0")
        if phase < 6:
            pid = marker(rf"stop={phase} committed={phase*128} stale=0 aliases=200/200 p95Ms=[0-9.]+")
            require("Process crashed" in log and "OK (1 test)" not in log, "expected process death")
            subprocess.run(adb + [f"test ! -d /proc/{pid} || (sleep 1 && test ! -d /proc/{pid})"],
                           check=True, timeout=15)
        else:
            pid = resumed
            require(f"run={run} reopened=30000 changes=1000 remaining=360 replayWrites=0 stale=0" in log,
                    "incomplete replay")
            require("aliases=1000/1000 p95Ms=" in log, "aliases")
            for lang in ("PL", "EN", "JA"):
                metrics = re.findall(rf"lang={lang} recall=(\d+)/100 p95Ms=([0-9.]+) outside=0", log)
                require(len(metrics) == 1 and 90 <= int(metrics[0][0]) <= 100
                        and float(metrics[0][1]) <= 200, lang)
                print(lang, *metrics[0])
            require(f"run={run} quality=PASS" in log, "quality")
        if phase > 1:
            require(resumed == pid, "wrong process")
    if phase in (0, 6):
        require(result.returncode == 0 and re.search(r"^OK \(1 test\)", log, re.M), "instrumentation")
    require(pid > 0 and pid not in pids, "process identity")
    pids.add(pid)
    print(f"run={run} phase={phase} pid={pid}", flush=True)

print(f"PASS run={run} rows=30000 changes=1000 interruptions=5 stale=0 rebuildingAliases=1000/1000")
RECOVERY

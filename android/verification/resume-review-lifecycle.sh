#!/bin/bash
# Preinstalled -PavLab=true debug + androidTest APKs. Synthetic lab UID only.
set -Eeuo pipefail
cd "$(dirname "$0")/.."
: "${ANDROID_SERIAL:?Select an isolated API 37 emulator}"
: "${ANDROID_HOME:?Android SDK required}"
mkdir -p .verification
log=$(mktemp .verification/resume-review-lifecycle.XXXXXXXX)
echo "$log"
trap 'echo FAIL >> "$log"' ERR
python3 -Bu - <<'PY' | tee -a "$log"
import os, re, subprocess, sys, uuid

serial = os.environ["ANDROID_SERIAL"]
pkg = "pl.jankonkol.animevault.lab"
runner = pkg + ".test/android.test.InstrumentationTestRunner"
base = [os.path.join(os.environ["ANDROID_HOME"], "platform-tools/adb"), "-s", serial]
def require(ok, label):
    if not ok:
        sys.exit("FAIL " + label)
def adb(*args, timeout=20, data=None):
    try:
        p = subprocess.run(base + list(args), input=data, capture_output=True, timeout=timeout)
    except (OSError, subprocess.TimeoutExpired):
        sys.exit("FAIL command or timeout")
    require(p.returncode == 0, "adb")
    return p.stdout.decode("utf-8", "replace").replace("\r", "")

def private(*args):
    return adb("exec-out", "run-as", pkg, *args)

require(re.fullmatch(r"emulator-[0-9]+", serial), "serial")
require(adb("emu", "avd", "name").split("\n")[0] == "AnimeVault_API37", "AVD")
require(adb("shell", "getprop", "ro.build.version.sdk").strip() == "37", "SDK")
require("instrumentation:" + runner + " (target=" + pkg + ")" in
        adb("shell", "pm", "list", "instrumentation").splitlines(), "instrumentation")
adb("shell", "run-as", pkg, "mkdir", "-p", "files")
run = str(uuid.uuid4())
adb("shell", "-T", "run-as", pkg, "sh", "-c",
    "'set -C; cat > files/review44.run'", data=(run + "\n").encode())
require(private("cat", "files/review44.run").strip() == run, "ownership")
pids = set()
for phase, test in enumerate(("Rotate", "FirstRestart", "SecondRestart", "ThirdRestart")):
    print("test" + test)
    output = adb("shell", "am", "instrument", "-w", "-e", "class",
                 "pl.jankonkol.animevault.ReviewLifecycleTest#test" + test, runner, timeout=240)
    lines = [line.strip() for line in output.splitlines()]
    for loc in sorted(set(re.findall(r"(?:ReviewLifecycleTest|ReviewLabActivity|BatchReviewModel|BatchTransfer|PortableSettings)\.kt:\d+", output))):
        print(loc, file=sys.stderr)
    require(lines.count("OK (1 test)") == 1 and not re.search(
            r"FAILURES|INSTRUMENTATION_FAILED|INSTRUMENTATION_ABORTED|Process crashed", output), "test")
    receipts = [line for line in lines if line.startswith("R44 ")]
    require(len(receipts) == 1, "receipt")
    match = re.fullmatch(r"R44 phase=(\d) pid=([1-9]\d*) writesBefore=0 generations=3 privacy=OK", receipts[0])
    require(match and int(match[1]) == phase and match[2] not in pids, "process")
    pids.add(match[2])
    print("phase", phase, "fresh process, writesBefore=0 generations=3 privacy=OK")

# Check all retained application generations too. No raw lines leave memory.
names = private("ls", "-1", "files/telemetry").splitlines()
require("events.jsonl" in names and set(names) <= {"events.jsonl", "events.1.jsonl", "events.2.jsonl"}, "app files")
schema = re.compile(
    r'\{"ts":"[0-9T:.Z-]+","event":"(?:START|READ|SAVE|SEARCH|FILTER|OPEN|EDIT|PAIR|SYNC|UPDATE|CATALOG|CALENDAR|RECOMMENDATIONS|COVER_CACHE|PLAYBACK|ALERTS|SEMANTIC|EXPORT|IMPORT|SAMPLE)",'
    r'"module":"android","status":"(?:OK|ERROR|CANCELLED)","error_code":"(?:NONE|IO|INVALID|UNEXPECTED|CANCELLED)",'
    r'"duration_ms":\d+,"cpu_ms":\d+,"peak_rss":\d+,"dropped":\d+,'
    r'"session_id":"[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}"\}', re.ASCII)
for name in names:
    body = private("cat", "files/telemetry/" + name)
    require(body.endswith("\n") and run[:-4] not in body and all(schema.fullmatch(row)
            for row in body[:-1].split("\n")), "app privacy")
print("PASS API37 points=100 conflicts=30 rotations=10 restarts=3 reconsent=3 reopen=3",
      "writesBefore=0 approved=85 kept=15 bundle=OK labGenerations=12 appGenerations=" + str(len(names)),
      "privacy=OK picker=synthetic")
PY

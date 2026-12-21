#!/bin/bash
# Project test runner only. Every provider selection and Back action is external.
set -Eeuo pipefail
cd "$(dirname "$0")/.."
: "${ANDROID_SERIAL:?Select the isolated AnimeVault emulator}"
[[ "$ANDROID_SERIAL" =~ ^emulator-[0-9]+$ ]]
device() { "$ANDROID_HOME/platform-tools/adb" -s "$ANDROID_SERIAL" "$@"; }
[[ "$(device emu avd name | tr -d '\r' | sed -n '1p')" == AnimeVault_API37 ]]
base=pl.jankonkol.animevault
sender=$base.lab
receiver=$base.lab.peer
runner=android.test.InstrumentationTestRunner
installed=$(device shell pm list instrumentation | tr -d '\r')
for pkg in "$sender" "$receiver"; do
    grep -Fxq "instrumentation:$pkg.test/$runner (target=$pkg)" <<< "$installed"
    device shell run-as "$pkg" mkdir -p files
    device shell run-as "$pkg" sh -c "'test ! -e files/resume35.run && test ! -e files/resume35.receipt'"
done
a=$(device shell run-as "$sender" id -u | tr -d '\r')
b=$(device shell run-as "$receiver" id -u | tr -d '\r')
[[ "$a" =~ ^[0-9]+$ && "$b" =~ ^[0-9]+$ && "$a" != "$b" ]]
run=$(python3 -B -c 'import uuid; print(uuid.uuid4())')
for pkg in "$sender" "$receiver"; do
    printf '%s\n' "$run" | device shell -T run-as "$pkg" dd of=files/resume35.run 2>/dev/null
done
log=$(mktemp .verification/resume-documents.XXXXXXXX)
echo "$log"
trap 'echo FAIL >> "$log"' ERR

phase() {
    echo "$2" | tee -a "$log"
    device shell am instrument -w -e class "$base.ResumeDocumentsTest#$2" "$1.test/$runner" 2>&1 |
        python3 -u -c '
import re, sys
ok = failed = False
for raw in sys.stdin:
    line = raw.strip()
    if line == "OK (1 test)":
        ok = True
    if re.search(r"FAILURES|INSTRUMENTATION_FAILED|INSTRUMENTATION_ABORTED|Process crashed", line):
        failed = True
    for loc in re.findall(r"(?:ResumeDocumentsTest|ResumeDocumentLabActivity|ResumeTransfer|CrossDeviceResumeTest)\.kt:\d+", line):
        print(loc)
    if re.fullmatch(r"SAF35 (wait=(CREATE|OPEN) file=35\d\d\.avpos cancel=[01]|phase=(send|sender|deny|accept|reopen) privacy=OK|restart=OK unchanged=OK|sent=20|cancel=10 writes=0|revoked=10 rejected=10 writes=0|accepted=20 deleted=1|resume=\d+ ext=(mp4|m3u8) deltaMs=\d+ foreign=0|resumed=20)", line):
        print(line)
sys.exit(0 if ok and not failed else 1)
' | tee -a "$log"
}

phase "$sender" testSend
phase "$sender" testSenderReopen
phase "$receiver" testDeny
phase "$receiver" testAccept
phase "$receiver" testReopen

python3 -B - "$log" <<'PY' | tee -a "$log"
import re, sys
lines = open(sys.argv[1]).read().splitlines()
def require(value):
    if not value:
        sys.exit("Incomplete SAF receipt")
for phase in ("send", "sender", "deny", "accept", "reopen"):
    require(lines.count(f"SAF35 phase={phase} privacy=OK") == 1)
for row in ("sent=20", "cancel=10 writes=0", "revoked=10 rejected=10 writes=0",
            "accepted=20 deleted=1", "resumed=20"):
    require(lines.count("SAF35 " + row) == 1)
require(lines.count("SAF35 restart=OK unchanged=OK") == 3)
waits = [x for x in lines if x.startswith("SAF35 wait=")]
create = [f"SAF35 wait=CREATE file={i}.avpos cancel=0" for i in range(3501,3521)]
cancel = [f"SAF35 wait={action} file={3531+i}.avpos cancel=1"
          for i, action in enumerate(["CREATE"]*5 + ["OPEN"]*5)]
receive = [f"SAF35 wait=OPEN file={i}.avpos cancel=0" for i in range(3520,3500,-1)]
require(waits == create + cancel + receive + receive)
rows = [x for x in lines if x.startswith("SAF35 resume=")]
require(len(rows) == 20)
worst = 0
for i, line in enumerate(rows,1):
    ext = "mp4" if i % 2 else "m3u8"
    m = re.fullmatch(rf"SAF35 resume={i} ext={ext} deltaMs=(\d+) foreign=0", line)
    require(m and int(m[1]) <= 1000)
    worst = max(worst, int(m[1]))
print(f"SAF35 evidence installations=2 mp4=10 hls=10 maxDeltaMs={worst} cancelled=10 revoked=10 rejected=10 deleted=1 privacy=OK")
PY
phase "$sender" testClean
phase "$receiver" testClean
echo 'SAF35 PASS cleanup=OK' | tee -a "$log"

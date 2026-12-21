#!/bin/bash
# Preinstalled lab + peer test APKs. BATCH_SAF=1 uses DocumentsUI with
# external selection (create, cancel, open). Default: only ciphertext crosses UIDs.
set -Eeuo pipefail
cd "$(dirname "$0")/.."
: "${ANDROID_SERIAL:?Select the isolated API 37 emulator}"
[[ "$ANDROID_SERIAL" =~ ^emulator-[0-9]+$ ]]
adb="$ANDROID_HOME/platform-tools/adb"
device() { "$adb" -s "$ANDROID_SERIAL" "$@"; }
avd=$(device emu avd name | tr -d '\r' | sed -n '1p')
[[ "$avd" == AnimeVault_API37 || "$avd" == AnimeVault_API37_rescue38 || "$avd" == rescue38 ]]
[[ "$(device shell getprop ro.build.version.sdk | tr -d '\r')" == 37 ]]
base=pl.jankonkol.animevault
sender=$base.lab
receiver=$base.lab.peer
runner=android.test.InstrumentationTestRunner
mode=pipe
case "${BATCH_SAF:-0}" in 0) ;; 1) mode=saf ;; *) exit 2 ;; esac
installed=$(device shell pm list instrumentation | tr -d '\r')
for pkg in "$sender" "$receiver"; do
    grep -Fxq "instrumentation:$pkg.test/$runner (target=$pkg)" <<< "$installed"
    device shell run-as "$pkg" mkdir -p files
    device shell run-as "$pkg" sh -c "'test ! -e files/resume41.run'"
done
a=$(device shell run-as "$sender" id -u | tr -d '\r')
b=$(device shell run-as "$receiver" id -u | tr -d '\r')
[[ "$a" =~ ^[0-9]+$ && "$b" =~ ^[0-9]+$ && "$a" != "$b" ]]
mkdir -p .verification
log=$(mktemp .verification/resume-batch.XXXXXXXX)
echo "$log"
trap 'echo FAIL >> "$log"' ERR
run=$(python3 -B -c 'import uuid; print(uuid.uuid4())')
suffix=$(python3 -B -c 'import secrets; print(secrets.token_hex(3))')
for pkg in "$sender" "$receiver"; do
    printf '%s\n%s\n%s\n' "$run" "$mode" "$suffix" |
        device shell -T run-as "$pkg" dd of=files/resume41.run 2>/dev/null
done
phase() {
    echo "$2" | tee -a "$log"
    device shell am instrument -w -e class "$base.ResumeBatchLabTest#$2" "$1.test/$runner" 2>&1 |
    python3 -Bu -c '
import re, sys
ok = failed = False
for raw in sys.stdin:
    line = raw.strip()
    if line == "OK (1 test)":
        ok = True
    if re.search(r"FAILURES|INSTRUMENTATION_FAILED|INSTRUMENTATION_ABORTED|Process crashed", line):
        failed = True
    for loc in re.findall(r"(?:ResumeBatchLabTest|ResumeBatch|ResumeDocumentLabActivity|ResumeTransfer|EncryptedPortable)\.kt:\d+", line):
        print(loc, file=sys.stderr)
    if re.fullmatch(r"B41 (picker=(CREATE|CANCEL|OPEN) file=41[a-f0-9]{6}\.avbatch|phase=(send|deny|accept|reopen|sender|cleanPeer|cleanLab) generations=3 privacy=OK|exported=100|denied=3 damaged=2 io=1 stale=1 interrupted=1 writes=0|restart=OK reviewed=100 conflicts=30 kept=15 replaced=15 inserted=70|restart=OK checked=100 lost=0|restart=OK source=100)", line):
        print(line)
sys.exit(0 if ok and not failed else 1)
' | tee -a "$log"
}
phase "$sender" testSend
if [[ "$mode" == pipe ]]; then
    device exec-out run-as "$sender" cat "files/resume41-$run.avbatch" |
        device shell -T run-as "$receiver" dd "of=files/resume41-$run.avbatch" 2>/dev/null
fi
phase "$receiver" testDeny
phase "$receiver" testAccept
phase "$receiver" testReopen
phase "$sender" testSender
phase "$receiver" testClean
phase "$sender" testClean
python3 -B - "$log" "$mode" "$suffix" <<'PY' | tee -a "$log"
import sys
log, mode, suffix = sys.argv[1:]
lines = open(log).read().splitlines()
expected = []
def phase(test, name, *rows):
    expected.append(test)
    expected.extend("B41 " + row for row in rows)
    expected.append("B41 phase=" + name + " generations=3 privacy=OK")
def picker(*actions):
    return ["picker=" + action + " file=41" + suffix + ".avbatch" for action in actions] if mode == "saf" else []
phase("testSend", "send", *picker("CREATE"), "exported=100")
phase("testDeny", "deny", *picker("CANCEL", "OPEN"), "denied=3 damaged=2 io=1 stale=1 interrupted=1 writes=0")
phase("testAccept", "accept", "restart=OK reviewed=100 conflicts=30 kept=15 replaced=15 inserted=70")
phase("testReopen", "reopen", "restart=OK checked=100 lost=0")
phase("testSender", "sender", "restart=OK source=100")
phase("testClean", "cleanPeer")
phase("testClean", "cleanLab")
if lines != expected:
    sys.exit("Incomplete batch receipt")
print("PASS API37 transport=" + mode + " installations=2 points=100/100 conflicts=30/30 lost=0 deniedOrInterruptedWrites=0 damagedWrites=0 generations=21 privacy=OK")
PY

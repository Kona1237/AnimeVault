#!/bin/bash
# Run after installing both lab app/test pairs. Only encrypted records cross UIDs.
set -Eeuo pipefail
cd "$(dirname "$0")/.."
: "${ANDROID_SERIAL:?Select the isolated AnimeVault emulator}"
[[ "$ANDROID_SERIAL" =~ ^emulator-[0-9]+$ ]] || exit 2
adb_device() { "$ANDROID_HOME/platform-tools/adb" -s "$ANDROID_SERIAL" "$@"; }
[[ "$(adb_device emu avd name | tr -d '\r' | sed -n '1p')" == AnimeVault_API37 ]] || exit 2
base=pl.jankonkol.animevault
primary=$base.lab
peer=$base.lab.peer
runner=android.test.InstrumentationTestRunner
installed=$(adb_device shell pm list instrumentation | tr -d '\r')
for pkg in "$primary" "$peer"; do
    grep -Fxq "instrumentation:$pkg.test/$runner (target=$pkg)" <<< "$installed"
done
uid_a=$(adb_device shell run-as "$primary" id -u | tr -d '\r')
uid_b=$(adb_device shell run-as "$peer" id -u | tr -d '\r')
[[ "$uid_a" =~ ^[0-9]+$ && "$uid_b" =~ ^[0-9]+$ && "$uid_a" != "$uid_b" ]]
mkdir -p .verification
log=$(mktemp .verification/resume-accessibility.XXXXXXXX)
echo "$log"
trap 'echo FAIL >> "$log"' ERR
run_id=$(python3 -B -c 'import uuid; print(uuid.uuid4())')
for pkg in "$primary" "$peer"; do
    adb_device shell run-as "$pkg" mkdir -p files
    printf '%s\n' "$run_id" | adb_device shell -T run-as "$pkg" dd of=files/resume38.run 2>/dev/null
done

phase() {
    local output
    printf '%s %s\n' "$1" "$2" | tee -a "$log"
    # Never persist raw instrumentation messages or exceptions.
    output=$(adb_device shell am instrument -w -e class "$base.ResumeAccessibilityTest#$2" \
        "$1.test/$runner" 2>&1 | tr -d '\r') || return 1
    if ! grep -Fxq 'OK (1 test)' <<< "$output" ||
        grep -Eq 'FAILURES|INSTRUMENTATION_FAILED|INSTRUMENTATION_ABORTED|Process crashed' <<< "$output"; then
        grep -Eo "ResumeAccessibilityTest.kt:[0-9]+|[a-zA-Z0-9_.]+(Exception|Error)|Process crashed" <<< "$output" | head -8 || true
        return 1
    fi
    case "$2" in
        testSend) grep -Fx 'phase=send privacy=OK' <<< "$output" >> "$log" ;;
        testImport)
            grep -Fx 'phase=import privacy=OK' <<< "$output" >> "$log"
            grep -Fx 'denied=3 writes=0' <<< "$output" >> "$log" ;;
        testReopen)
            grep -Fx 'phase=reopen privacy=OK' <<< "$output" >> "$log"
            grep -Fx 'processChanged=1 cancelled=5 writes=0' <<< "$output" >> "$log"
            grep -E '^case=[0-9]+ kind=(resume|legacy|audio|description|captions) ext=(mp4|m3u8) deltaMs=[0-9]+ foreign=0$' <<< "$output" >> "$log" ;;
        testClean) echo 'cleanup=OK' >> "$log" ;;
        *) return 1 ;;
    esac
}
direction() {
    phase "$1" testSend
    adb_device exec-out run-as "$1" cat files/resume38-$run_id.avpos |
        adb_device shell -T run-as "$2" dd of=files/resume38-$run_id.avpos 2>/dev/null
    phase "$2" testImport
    phase "$2" testReopen
}
direction "$primary" "$peer"
direction "$peer" "$primary"
phase "$primary" testClean
phase "$peer" testClean

awk '
/^case=/ {
    split($1, id, "=")
    n=id[2]+0
    if (seen[n]++ || n < 0 || n >= 70 || $3 != (n%2 ? "ext=m3u8" : "ext=mp4")) bad=1
    want = n < 40 ? "resume" : n < 60 ? "legacy" : (n==60 || n==65 || n==68) ? "audio" : (n==62 || n==64 || n==66) ? "captions" : "description"
    if ($2 != ("kind=" want)) bad=1
    split($4, parts, "=")
    delta=parts[2]+0
    if (delta > worst) worst=delta
    rows++
}
/^phase=.* privacy=OK$/ { privacy++ }
/^processChanged=1 cancelled=5 writes=0$/ { reopen++ }
/^denied=3 writes=0$/ { denied++ }
/^cleanup=OK$/ { clean++ }
END {
    if (bad || rows != 70 || worst > 1000 || privacy != 6 || reopen != 2 || denied != 2 || clean != 2) exit 1
    printf "Media3 PASS installations=2 resumed=40/40 mp4=20 hls=20 maxDeltaMs=%d legacy=20/20 fallback=10/10 deniedWrites=0 privacy=OK\n", worst
}' "$log" | tee -a "$log"

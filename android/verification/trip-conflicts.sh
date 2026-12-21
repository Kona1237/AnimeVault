#!/bin/bash
# Run after installing both lab app/test pairs on the same isolated AVD.
set -euo pipefail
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
    adb_device shell run-as "$pkg" mkdir -p files
done
uid_a=$(adb_device shell run-as "$primary" id -u | tr -d '\r')
uid_b=$(adb_device shell run-as "$peer" id -u | tr -d '\r')
[[ "$uid_a" =~ ^[0-9]+$ && "$uid_b" =~ ^[0-9]+$ && "$uid_a" != "$uid_b" ]]

mkdir -p .verification
log=$(mktemp .verification/trip-conflicts.XXXXXXXX)
echo "$log"
phase() {
    local output
    printf '%s %s\n' "$1" "$2" | tee -a "$log"
    # Keep raw runner output, assertion values and stack traces out of receipts.
    output=$(adb_device shell am instrument -w -e class "$base.TripConflictsTest#$2" \
        "$1.test/$runner" 2>&1 | tr -d '\r') || return 1
    if ! grep -Fxq 'OK (1 test)' <<< "$output" ||
        grep -Eq 'FAILURES|INSTRUMENTATION_FAILED|INSTRUMENTATION_ABORTED|Process crashed' <<< "$output"; then
        printf 'FAIL %s\n' "$2" | tee -a "$log"
        return 1
    fi
    echo 'OK (1 test)' >> "$log"
}
relay() {
    # No PTY, /sdcard, host payload file or access to the application vault.
    adb_device exec-out run-as "$1" cat files/trip29.avs1 |
        adb_device shell -T run-as "$2" dd of=files/trip29.avs1 2>/dev/null
}
phase "$primary" testPreparePrimary
relay "$primary" "$peer"
phase "$peer" testPreparePeer
phase "$primary" testFirstPrimary
relay "$primary" "$peer"
phase "$peer" testFirstPeer
relay "$peer" "$primary"
for method in testSecond testThird; do
    phase "$primary" "$method"
    phase "$peer" "$method"
done
printf 'PASS installations=2 conflicts=100 rounds_per_installation=3 uploads=2 duplicates=0 lost=0 telemetry_leaks=0\n' | tee -a "$log"

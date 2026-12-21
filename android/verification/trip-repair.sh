#!/bin/bash
set -euo pipefail
cd "$(dirname "$0")/.."
case "${1:-prepare}" in
    prepare) method=testRepairPrepare; phase=1; next=resume ;;
    resume) method=testRepairResume; phase=2; next=finish ;;
    finish) method=testRepairFinish; phase=3; next= ;;
    *) echo "Use prepare, resume or finish" >&2; exit 2 ;;
esac
: "${ANDROID_SERIAL:?Select an isolated AnimeVault emulator}"
: "${ANDROID_HOME:?Set the Android SDK path}"
[[ "$ANDROID_SERIAL" =~ ^emulator-[0-9]+$ ]]
adb=("$ANDROID_HOME/platform-tools/adb" -s "$ANDROID_SERIAL")
test "$("${adb[@]}" emu avd name | head -1 | tr -d '\r')" = AnimeVault_API37
test "$("${adb[@]}" shell getprop sys.boot_completed | tr -d '\r')" = 1
mkdir -p .verification
log=$(mktemp ".verification/trip34.$phase.XXXXXXXX")
echo "$log"
"${adb[@]}" shell am instrument -w -e class \
    "pl.jankonkol.animevault.TripPrioritiesTest#$method" \
    pl.jankonkol.animevault.lab.test/android.test.InstrumentationTestRunner | tee "$log"
grep -q '^OK (1 test)' "$log"
case "$phase" in
    1) changes=4; repaired=60; hits=0 ;;
    2) changes=8; repaired=120; hits=0 ;;
    3) changes=10; repaired=150; hits=1000 ;;
esac
grep -Eq "trip34 run=[0-9a-f-]{36} phase=$phase boot=[0-9]+ rows=1000 missing=100 corrupt=50 changes=$changes repaired=$repaired protectedFirst=60 cellular=0 repeats=0 progressChanges=0 offlineHits=$hits([^0-9]|$)" "$log"
if [[ -n "$next" ]]; then
    echo "Restart the same AVD exactly once without clearing data, then run bash verification/trip-repair.sh $next"
else
    echo "PASS: two verified Android restarts, ten simulated network changes"
fi

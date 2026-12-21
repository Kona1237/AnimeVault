#!/bin/bash
set -euo pipefail
cd "$(dirname "$0")/.."
case "${1:-prepare}" in
    prepare) method=testPrepare; phase=1; next=resume ;;
    resume) method=testResume; phase=2; next=finish ;;
    finish) method=testFinish; phase=3; next= ;;
    *) echo "Use prepare, resume or finish" >&2; exit 2 ;;
esac
: "${ANDROID_SERIAL:?Select an isolated AnimeVault emulator}"
: "${ANDROID_HOME:?Set the Android SDK path}"
[[ "$ANDROID_SERIAL" =~ ^emulator-[0-9]+$ ]]
adb=("$ANDROID_HOME/platform-tools/adb" -s "$ANDROID_SERIAL")
test "$("${adb[@]}" emu avd name | head -1 | tr -d '\r')" = AnimeVault_API37
test "$("${adb[@]}" shell getprop sys.boot_completed | tr -d '\r')" = 1
mkdir -p .verification
log=$(mktemp ".verification/trip31.$phase.XXXXXXXX")
echo "$log"
"${adb[@]}" shell am instrument -w -e class \
    "pl.jankonkol.animevault.TripPrioritiesTest#$method" \
    pl.jankonkol.animevault.lab.test/android.test.InstrumentationTestRunner | tee "$log"
grep -q '^OK (1 test)' "$log"
grep -Eq "trip31 run=[0-9a-f-]+ phase=$phase boot=[0-9]+ .*lists=3 protectedLost=0 preview=PASS" "$log"
case "$phase" in
    1) grep -Eq 'changes=2 edits=50 saved=[0-9]+ offlineHits=0 warnings=PASS writes=NOT_RUN' "$log" ;;
    2) grep -Eq 'changes=4 edits=100 saved=[0-9]+ offlineHits=0 warnings=PASS writes=PASS' "$log" ;;
esac
if [[ -n "$next" ]]; then
    echo "Restart the same AVD once without clearing data, then run bash verification/trip-priorities.sh $next"
else
    grep -Eq 'changes=5 edits=100 saved=1000 offlineHits=1000 warnings=PASS writes=PASS' "$log"
fi

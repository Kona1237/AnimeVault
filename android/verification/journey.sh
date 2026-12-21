#!/bin/sh
set -eu
cd "$(dirname "$0")/.."
: "${ANDROID_SERIAL:?Select an isolated AnimeVault emulator}"
case "$ANDROID_SERIAL" in emulator-*) ;; *) exit 2 ;; esac
adb="$ANDROID_HOME/platform-tools/adb"
test "$("$adb" -s "$ANDROID_SERIAL" emu avd name | head -1 | tr -d '\r')" = AnimeVault_API37
mkdir -p .verification
logs=$(mktemp -d .verification/journey.XXXXXXXX)
echo "$logs"
for i in 1 2 3; do
    for phase in Offline Resume; do
        log="$logs/$i-$phase.log"
        "$adb" -s "$ANDROID_SERIAL" shell am instrument -w -e class \
            "pl.jankonkol.animevault.VaultJourneyTest#test$phase" \
            pl.jankonkol.animevault.lab.test/android.test.InstrumentationTestRunner > "$log"
        grep -q '^OK (1 test)' "$log" || { echo "FAIL $i $phase"; exit 1; }
        echo "PASS $i $phase"
    done
done

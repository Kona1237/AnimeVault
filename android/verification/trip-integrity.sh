#!/bin/bash
set -euo pipefail
cd "$(dirname "$0")/.."
: "${ANDROID_SERIAL:?Select an isolated AnimeVault emulator}"
: "${ANDROID_HOME:?Set the Android SDK path}"
[[ "$ANDROID_SERIAL" =~ ^emulator-[0-9]+$ ]]
adb=("$ANDROID_HOME/platform-tools/adb" -s "$ANDROID_SERIAL")
avd=$("${adb[@]}" emu avd name | tr -d '\r' | sed -n '1p')
api=$("${adb[@]}" shell getprop ro.build.version.sdk | tr -d '\r')
case "$avd:$api" in
    AnimeVault_API26:26|AnimeVault_API37:37) ;;
    *) echo "Unexpected AVD or SDK" >&2; exit 2 ;;
esac
test "$("${adb[@]}" shell getprop sys.boot_completed | tr -d '\r')" = 1
mkdir -p .verification
log=$(mktemp ".verification/trip37.$api.XXXXXXXX")
echo "$log"
# Persist only the aggregate receipt. Instrumentation failure text may contain app data.
"${adb[@]}" shell am instrument -w -e class \
    "pl.jankonkol.animevault.TripIntegrityTest#testMigrationAndRepair" \
    pl.jankonkol.animevault.lab.test/android.test.InstrumentationTestRunner |
    tr -d '\r' | awk -v api="$api" '
    /^OK \(1 test\)$/ { ok++; print }
    /trip37 run=/ {
        sub(/^.*trip37 run=/, "trip37 run=")
        if ($0 !~ /^trip37 run=[0-9a-f-]+ api=(26|37) rows=1000 migrated=1000 lostMetadata=80 truncated=100 substitutions=50 detected=150 spaceStops=3 repaired=150 healthyDownloads=0 libraryChanges=0 budgetViolations=0 cap=16777216 peak=[0-9]+ checks=[0-9]+ offlineHits=1000$/) exit 1
        if (length($2) != 40 || $3 != "api=" api) exit 1
        split($16, peak, "=")
        split($17, checks, "=")
        if (peak[2]+0 < 1 || peak[2]+0 > 16777216 || checks[2]+0 < 2000) exit 1
        receipts++
        print
    }
    END { if (ok != 1 || receipts != 1) exit 1 }
    ' | tee "$log"
echo "PASS API $api only. Acceptance requires a separate run on both APIs."

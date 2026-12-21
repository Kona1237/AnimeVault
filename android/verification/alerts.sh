#!/bin/sh
set -eu
cd "$(dirname "$0")/.."
: "${ANDROID_SERIAL:?Select an isolated AnimeVault emulator}"
case "$ANDROID_SERIAL" in emulator-*) ;; *) exit 2 ;; esac
adb="$ANDROID_HOME/platform-tools/adb"
test "$("$adb" -s "$ANDROID_SERIAL" emu avd name | head -1 | tr -d '\r')" = AnimeVault_API37
mkdir -p .verification
logs=$(mktemp -d .verification/journey.XXXXXXXX)
run() {
    "$adb" -s "$ANDROID_SERIAL" shell am instrument -w -e class \
        "pl.jankonkol.animevault.NotificationJourneyTest#$1" \
        pl.jankonkol.animevault.lab.test/android.test.InstrumentationTestRunner > "$logs/$1.log"
    grep '^OK (' "$logs/$1.log"
}
run testGranted
"$adb" -s "$ANDROID_SERIAL" shell pm revoke pl.jankonkol.animevault.lab android.permission.POST_NOTIFICATIONS
run testRevoked

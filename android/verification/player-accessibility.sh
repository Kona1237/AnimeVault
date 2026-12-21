#!/bin/sh
set -eu
cd "$(dirname "$0")/.."
: "${ANDROID_SERIAL:?Select an isolated AnimeVault emulator}"
case "$ANDROID_SERIAL" in emulator-*) ;; *) exit 2 ;; esac
adb="$ANDROID_HOME/platform-tools/adb"
test "$("$adb" -s "$ANDROID_SERIAL" emu avd name | head -1 | tr -d '\r')" = AnimeVault_API37
mkdir -p .verification
logs=$(mktemp -d .verification/player-accessibility.XXXXXXXX)
echo "$logs"
for test in AccessibilityPlayerTest#testControls AccessibilityPlayerTest#testReopen; do
    "$adb" -s "$ANDROID_SERIAL" shell am instrument -w -e class \
        "pl.jankonkol.animevault.$test" pl.jankonkol.animevault.lab.test/android.test.InstrumentationTestRunner > "$logs/$test.log"
    head -14 "$logs/$test.log"
    grep -q '^OK (' "$logs/$test.log"
done

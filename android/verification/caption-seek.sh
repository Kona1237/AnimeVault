#!/bin/sh
set -eu
cd "$(dirname "$0")/.."
: "${ANDROID_SERIAL:?Select an isolated AnimeVault emulator}"
case "$ANDROID_SERIAL" in emulator-*) ;; *) exit 2 ;; esac
adb="$ANDROID_HOME/platform-tools/adb"
test "$("$adb" -s "$ANDROID_SERIAL" emu avd name | head -1 | tr -d '\r')" = AnimeVault_API37
mkdir -p .verification
logs=$(mktemp -d .verification/caption-seek.XXXXXXXX)
echo "$logs"
log="$logs/CaptionSeekTest.log"
"$adb" -s "$ANDROID_SERIAL" shell am instrument -w -e class \
    pl.jankonkol.animevault.CaptionSeekTest pl.jankonkol.animevault.lab.test/android.test.InstrumentationTestRunner > "$log"
cat "$log"
grep -Fq 'caption-seek mp4 50/50 total=50/100 foreign=0' "$log"
grep -Fq 'caption-seek m3u8 50/50 total=100/100 foreign=0' "$log"
grep -Eq '^OK \(1 test\)[[:space:]]*$' "$log"
echo 'PASS caption-seek 100/100 foreign=0'

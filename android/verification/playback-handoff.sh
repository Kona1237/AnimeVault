#!/bin/bash
set -euo pipefail
cd "$(dirname "$0")/.."
: "${ANDROID_SERIAL:?Select an isolated AnimeVault emulator}"
case "$ANDROID_SERIAL" in emulator-*) ;; *) exit 2 ;; esac
adb="$ANDROID_HOME/platform-tools/adb"
test "$("$adb" -s "$ANDROID_SERIAL" emu avd name | sed -n '1p' | tr -d '\r')" = AnimeVault_API37
mkdir -p .verification
logs=$(mktemp -d .verification/playback-handoff.XXXXXXXX)
echo "$logs"
runner=pl.jankonkol.animevault.lab.test/android.test.InstrumentationTestRunner
for method in testSeed testReopen; do
    log="$logs/$method.log"
    "$adb" -s "$ANDROID_SERIAL" shell am instrument -w -e class \
        "pl.jankonkol.animevault.PlaybackHandoffTest#$method" "$runner" | tr -d '\r' > "$log"
    grep -Eq '^OK \(1 test\)$' "$log" || { echo "$method FAIL"; exit 1; }
done
grep -qx 'processChanged=1 privacy=OK resumed=20' "$log"
awk '
/^handoff=/ {
    n++
    if (NF != 5 || $1 != ("handoff=" n) || $2 != (n % 2 ? "ext=mp4" : "ext=m3u8") ||
        $3 !~ /^deltaMs=[0-9]+$/ || $4 != "tracks=OK" || $5 != "foreign=0") bad=1
    split($3, parts, "=")
    delta=parts[2]+0
    if (delta > worst) worst=delta
}
END {
    if (bad || n != 20 || worst > 1000) exit 1
    printf "Media3 PASS resumed=20/20 mp4=10 hls=10 maxDeltaMs=%d tracks=OK foreign=0 privacy=OK processChanged=1\n", worst
}' "$log"

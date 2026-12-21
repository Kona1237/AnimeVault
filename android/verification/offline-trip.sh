#!/bin/bash
set -euo pipefail
cd "$(dirname "$0")/.."
: "${ANDROID_SERIAL:?Select an isolated AnimeVault emulator}"
case "$ANDROID_SERIAL" in emulator-*) ;; *) exit 2 ;; esac
adb="$ANDROID_HOME/platform-tools/adb"
test "$("$adb" -s "$ANDROID_SERIAL" emu avd name | head -1 | tr -d '\r')" = AnimeVault_API37
mkdir -p .verification
log=$(mktemp .verification/trip.XXXXXXXX)
echo "$log"
case "${1:-prepare}" in
prepare)
    abi=$("$adb" -s "$ANDROID_SERIAL" shell getprop ro.product.cpu.abi | tr -d '\r')
    ./gradlew --offline --max-workers=2 -PavLab=true -PanimeVaultAbi="$abi" \
        :app:assembleDebug :app:assembleDebugAndroidTest > "$log.build" 2>&1 || { grep -E '^e:|FAILED' "$log.build"; exit 1; }
    for f in app/build/outputs/apk/{debug/app-debug,androidTest/debug/app-debug-androidTest}.apk; do
        "$adb" -s "$ANDROID_SERIAL" install -r "$f"
    done
    method=testPrepare ;;
resume) method=testResume ;;
*) exit 2 ;;
esac
"$adb" -s "$ANDROID_SERIAL" shell am instrument -w -e class \
    "pl.jankonkol.animevault.OfflineTripTest#$method" \
    pl.jankonkol.animevault.lab.test/android.test.InstrumentationTestRunner | tee "$log"
grep -q '^OK (1 test)' "$log"
if [[ $method == testPrepare ]]; then echo "Restart AVD, then run bash verification/offline-trip.sh resume"; fi

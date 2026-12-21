#!/bin/bash
set -euo pipefail
cd "$(dirname "$0")/.."
: "${ANDROID_SERIAL:?Select AnimeVault_API37}"
adb="$ANDROID_HOME/platform-tools/adb"
[[ "$ANDROID_SERIAL" == emulator-* ]]
test "$("$adb" -s "$ANDROID_SERIAL" emu avd name | head -1 | tr -d '\r')" = AnimeVault_API37
mkdir -p .verification
dir=$(mktemp -d .verification/saf.XXXXXXXX)
echo "$dir"
check_case() {
    "$adb" -s "$ANDROID_SERIAL" shell am instrument -w -e class \
        "pl.jankonkol.animevault.MigrationSafTest#$2" \
        "pl.jankonkol.animevault.$1.lab.test/android.test.InstrumentationTestRunner" | tee "$dir/$1-$2.log"
    grep -q '^OK (1 test)' "$dir/$1-$2.log"
}
case "${1:-prepare}" in
prepare)
    for profile in source target; do
        ./gradlew --offline --max-workers=2 -PavLab=true -PmigrationProfile="$profile" -PanimeVaultAbi=arm64-v8a \
            :app:assembleDebug :app:assembleDebugAndroidTest >"$dir/$profile.log" 2>&1 || { tail -25 "$dir/$profile.log"; exit 1; }
        for f in app/build/outputs/apk/{debug/app-debug,androidTest/debug/app-debug-androidTest}.apk; do
            "$adb" -s "$ANDROID_SERIAL" install -r "$f"
        done
        check_case "$profile" testPrepare
    done
    echo 'Profiles ready. Use MigrationLabActivity in each package and follow android/README.md. Verification still pending.'
    ;;
empty) check_case target testEmpty ;;
verify) check_case target testReconcile ;;
*) exit 2 ;;
esac

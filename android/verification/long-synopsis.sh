#!/bin/bash
set -euo pipefail
cd "$(dirname "$0")/.."
: "${ANDROID_SERIAL:?Select an isolated AnimeVault emulator}"
case "$ANDROID_SERIAL" in emulator-*) ;; *) exit 2 ;; esac
adb="$ANDROID_HOME/platform-tools/adb"
test "$("$adb" -s "$ANDROID_SERIAL" emu avd name | head -1 | tr -d '\r')" = AnimeVault_API37
mini=true
e5=false
(
    cd .verification/granite/mini
    shasum -a 256 -c <<'HASH'
66fc00f5f29afcaff34092e1bdd20008ca3918265a82fb9695a551e510cc4ebc  model_quantized.onnx
b60b6b43406a48bf3638526314f3d232d97058bc93472ff2de930d43686fa441  tokenizer.json
HASH
)
abi=$("$adb" -s "$ANDROID_SERIAL" shell getprop ro.product.cpu.abi | tr -d '\r')
./gradlew --offline --max-workers=2 -PavLab=true -PgraniteFixture=true -PminiFixture="$mini" -Pe5Fixture="$e5" -PanimeVaultAbi="$abi" \
    :app:assembleDebug :app:assembleDebugAndroidTest > .verification/granite/build.log 2>&1
for f in app/build/outputs/apk/{debug/app-debug,androidTest/debug/app-debug-androidTest}.apk; do
    "$adb" -s "$ANDROID_SERIAL" install -r "$f"
done
log=$(mktemp .verification/granite/long.XXXXXXXX)
echo "$log"
"$adb" -s "$ANDROID_SERIAL" shell am instrument -w -e class \
    'pl.jankonkol.animevault.LongSynopsisTest#testLong' \
    pl.jankonkol.animevault.lab.test/android.test.InstrumentationTestRunner | tee "$log"
grep -q '^OK (1 test)' "$log"

grep -q 'reopened=300 stale=0' "$log"

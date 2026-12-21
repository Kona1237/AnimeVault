#!/bin/bash
set -euo pipefail
cd "$(dirname "$0")/.."
: "${ANDROID_SERIAL:?Select an isolated AnimeVault emulator}"
case "$ANDROID_SERIAL" in emulator-*) ;; *) exit 2 ;; esac
adb="$ANDROID_HOME/platform-tools/adb"
test "$("$adb" -s "$ANDROID_SERIAL" emu avd name | head -1 | tr -d '\r')" = AnimeVault_API37
(
    cd .verification/granite/e5
    shasum -a 256 -c <<'HASH'
f80102d3f2a1229f387d3c81909990d8945513e347b0eab049f7de3c6f98c193  model_quantized.onnx
0b44a9d7b51c3c62626640cda0e2c2f70fdacdc25bbbd68038369d14ebdf4c39  tokenizer.json
HASH
)
abi=$("$adb" -s "$ANDROID_SERIAL" shell getprop ro.product.cpu.abi | tr -d '\r')
./gradlew --offline --max-workers=2 -PavLab=true -PgraniteFixture=true -Pe5Fixture=true -PanimeVaultAbi="$abi" \
    :app:assembleDebug :app:assembleDebugAndroidTest > .verification/granite/build.log 2>&1
for f in app/build/outputs/apk/{debug/app-debug,androidTest/debug/app-debug-androidTest}.apk; do
    "$adb" -s "$ANDROID_SERIAL" install -r "$f"
done
log=$(mktemp .verification/granite/run.XXXXXXXX)
echo "$log"
"$adb" -s "$ANDROID_SERIAL" shell am instrument -w -e class \
    'pl.jankonkol.animevault.MultilingualSearchTest#testMultilingual' \
    pl.jankonkol.animevault.lab.test/android.test.InstrumentationTestRunner | tee "$log"
grep -q '^OK (1 test)' "$log"
for lang in PL EN JA; do grep -q "lang=$lang recall=" "$log"; done
for method in testSave testResume; do
    result=$(mktemp .verification/granite/version.XXXXXXXX)
    "$adb" -s "$ANDROID_SERIAL" shell am instrument -w -e class \
        "pl.jankonkol.animevault.VectorStoreTest#$method" \
        pl.jankonkol.animevault.lab.test/android.test.InstrumentationTestRunner | tee "$result"
    grep -q '^OK (1 test)' "$result"
done

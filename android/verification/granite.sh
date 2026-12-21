#!/bin/bash
set -euo pipefail
cd "$(dirname "$0")/.."
: "${ANDROID_SERIAL:?Select an isolated AnimeVault emulator}"
case "$ANDROID_SERIAL" in emulator-*) ;; *) exit 2 ;; esac
adb="$ANDROID_HOME/platform-tools/adb"
test "$("$adb" -s "$ANDROID_SERIAL" emu avd name | head -1 | tr -d '\r')" = AnimeVault_API37
(
    cd .verification/granite/fixture
    shasum -a 256 -c <<'HASH'
704c1ebca5fbb7cd83ced41827658ac4c9990c64f7f2874d22b78044e5022e22  model.onnx
51947676cae1f991fa51c6b9a24e14ee5460e5f0b9f692f13bb3159829d1592a  tokenizer.json
HASH
)
abi=$("$adb" -s "$ANDROID_SERIAL" shell getprop ro.product.cpu.abi | tr -d '\r')
./gradlew --offline --max-workers=2 -PavLab=true -PgraniteFixture=true -PanimeVaultAbi="$abi" \
    :app:assembleDebug :app:assembleDebugAndroidTest > .verification/granite/build.log 2>&1
for f in app/build/outputs/apk/{debug/app-debug,androidTest/debug/app-debug-androidTest}.apk; do
    "$adb" -s "$ANDROID_SERIAL" install -r "$f"
done
log=$(mktemp .verification/granite/run.XXXXXXXX)
"$adb" -s "$ANDROID_SERIAL" shell am instrument -w -e class \
    'pl.jankonkol.animevault.GraniteJourneyTest#testRecall' \
    pl.jankonkol.animevault.lab.test/android.test.InstrumentationTestRunner | tee "$log"
grep -q '^OK (1 test)' "$log"
grep -q 'hits=.*p95_us=' "$log"
for method in testSave testResume; do
    log=$(mktemp .verification/granite/index.XXXXXXXX)
    "$adb" -s "$ANDROID_SERIAL" shell am instrument -w -e class \
        "pl.jankonkol.animevault.VectorStoreTest#$method" \
        pl.jankonkol.animevault.lab.test/android.test.InstrumentationTestRunner | tee "$log"
    grep -q '^OK (1 test)' "$log"
done

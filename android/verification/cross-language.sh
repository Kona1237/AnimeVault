#!/bin/bash
set -euo pipefail
cd "$(dirname "$0")/.."
: "${ANDROID_SERIAL:?Select an isolated AnimeVault emulator}"
case "$ANDROID_SERIAL" in emulator-*) ;; *) exit 2 ;; esac
adb="$ANDROID_HOME/platform-tools/adb"
test "$("$adb" -s "$ANDROID_SERIAL" emu avd name | head -1 | tr -d '\r')" = AnimeVault_API37
echo '0b5941fad6c9628f6ed600b1ec0b8415c5b011fba9758de99115de2692900709  app/src/labTest/java/CrossCorpus.kt' | shasum -a 256 -c -
models=(Granite E5 MiniLM)
if [[ ${1:-} == mini ]]; then models=(MiniLM); fi
for name in "${models[@]}"; do
mini=false
e5=false
if [[ $name == Granite ]]; then
(
    cd .verification/granite/fixture
    shasum -a 256 -c <<'HASH'
704c1ebca5fbb7cd83ced41827658ac4c9990c64f7f2874d22b78044e5022e22  model.onnx
51947676cae1f991fa51c6b9a24e14ee5460e5f0b9f692f13bb3159829d1592a  tokenizer.json
HASH
)
elif [[ $name == E5 ]]; then
e5=true
(
    cd .verification/granite/e5
    shasum -a 256 -c <<'HASH'
f80102d3f2a1229f387d3c81909990d8945513e347b0eab049f7de3c6f98c193  model_quantized.onnx
0b44a9d7b51c3c62626640cda0e2c2f70fdacdc25bbbd68038369d14ebdf4c39  tokenizer.json
HASH
)
else
mini=true
(
    cd .verification/granite/mini
    shasum -a 256 -c <<'HASH'
66fc00f5f29afcaff34092e1bdd20008ca3918265a82fb9695a551e510cc4ebc  model_quantized.onnx
b60b6b43406a48bf3638526314f3d232d97058bc93472ff2de930d43686fa441  tokenizer.json
HASH
)
fi
abi=$("$adb" -s "$ANDROID_SERIAL" shell getprop ro.product.cpu.abi | tr -d '\r')
./gradlew --offline --max-workers=2 -PavLab=true -PgraniteFixture=true -PminiFixture="$mini" -Pe5Fixture="$e5" -PanimeVaultAbi="$abi" \
    :app:assembleDebug :app:assembleDebugAndroidTest > .verification/granite/build.log 2>&1
for f in app/build/outputs/apk/{debug/app-debug,androidTest/debug/app-debug-androidTest}.apk; do
    "$adb" -s "$ANDROID_SERIAL" install -r "$f"
done
log=$(mktemp .verification/granite/cross.XXXXXXXX)
echo "$log"
"$adb" -s "$ANDROID_SERIAL" shell am instrument -w -e class \
    'pl.jankonkol.animevault.CrossLanguageTest#testCross' \
    pl.jankonkol.animevault.lab.test/android.test.InstrumentationTestRunner | tee "$log"
grep -q '^OK (1 test)' "$log"

grep -q "$name macroF1=.*writes=0" "$log"
for pair in PL-EN EN-JA JA-PL; do grep -q "$name $pair recall=" "$log"; done
done

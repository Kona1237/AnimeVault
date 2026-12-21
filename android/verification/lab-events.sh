#!/bin/bash
# Run immediately after instrumentation, once the lab process has stopped.
set -euo pipefail
cd "$(dirname "$0")/../.."
: "${ANDROID_SERIAL:?Select an isolated Android emulator}"
[[ "$ANDROID_SERIAL" =~ ^emulator-[0-9]+$ ]]
adb=("$ANDROID_HOME/platform-tools/adb" -s "$ANDROID_SERIAL")
case "$("${adb[@]}" emu avd name | tr -d '\r' | sed -n '1p')" in
    AnimeVault_API26|AnimeVault_API37) ;;
    *) exit 2 ;;
esac
lab() { "${adb[@]}" exec-out run-as pl.jankonkol.animevault.lab "$@"; }
case "${1:-}" in
    SEARCH|SEMANTIC|COVER_CACHE) ;;
    *) exit 2 ;;
esac
run=$(lab cat "cache/last-checked-$1")
[[ "$run" =~ ^checked-[a-f0-9-]{36}$ ]]
dir="cache/$run/telemetry"
[[ "$(lab stat -c %a "$dir")" == 700 ]]
files=0
rows=0
names=$(lab ls -1 "$dir")
while IFS= read -r name; do
    case "$name" in
        events.jsonl|events.1.jsonl|events.2.jsonl) ;;
        *) exit 1 ;;
    esac
    path="$dir/$name"
    [[ "$(lab stat -c %a "$path")" == 600 ]]
    count=$(lab cat "$path" | cargo run --quiet --locked --offline \
        --manifest-path rust/animevault_core/Cargo.toml --example lab_events)
    [[ "$count" =~ ^[1-9][0-9]*$ ]]
    rows=$((rows + count))
    files=$((files + 1))
done <<< "$names"
(( files >= 1 && files <= 3 ))
echo "PASS files=$files rows=$rows permissions=700/600 invalid=0"

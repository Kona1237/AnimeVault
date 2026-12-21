#!/bin/bash
set -euo pipefail
cd "$(dirname "$0")/../.."
mkdir -p android/.verification
out=$(mktemp -d android/.verification/semantic-index.XXXXXXXX)
echo "$out"
manifest=rust/animevault_core/android/Cargo.toml
cargo test --locked --offline --release --manifest-path "$manifest" semantic_index_benchmark -- --ignored --nocapture --test-threads=1 2>&1 | tee "$out/benchmark.log"
grep -q 'test result: ok. 1 passed' "$out/benchmark.log"

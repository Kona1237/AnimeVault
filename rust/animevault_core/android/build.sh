#!/bin/bash
set -eu
cd "$(dirname "$0")"
export PATH="$HOME/.cargo/bin:$PATH"
out=$1
if [ "$2" = host ]; then
    cargo build --locked --release
    mkdir -p "$out"
    case "$(uname)" in Darwin) ext=dylib ;; *) ext=so ;; esac
    cp "target/release/libvault_discovery.$ext" "$out/"
    exit
fi
ndk="${ANDROID_NDK_HOME:-$ANDROID_HOME/ndk/28.2.13676358}"
for pair in arm64-v8a:aarch64-linux-android armeabi-v7a:armv7-linux-androideabi x86:i686-linux-android x86_64:x86_64-linux-android; do
    abi=${pair%:*}
    target=${pair#*:}
    if [[ "$2" != all && "$2" != "$abi" ]]; then continue; fi
    compiler=${target/armv7-/armv7a-}
    bin=$(echo "$ndk"/toolchains/llvm/prebuilt/*/bin)
    RUSTFLAGS="-Clinker=$bin/${compiler}26-clang -Clink-arg=-Wl,-z,max-page-size=16384" cargo build --locked --release --target "$target"
    mkdir -p "$out/$abi"
    cp "target/$target/release/libvault_discovery.so" "$out/$abi"
done

#!/bin/bash
set -euo pipefail
cd "$(dirname "$0")"
: "${JAVA_HOME:?JDK 21 required}" "${ANDROID_HOME:?Android SDK 35 required}"
sdk="$ANDROID_HOME/platforms/android-35/android.jar"
test -f "$sdk"
cache="$PWD/../../.verification/coil"
mkdir -p "$cache"
base=https://repo.maven.apache.org/maven2
for artifact in \
    io/coil-kt/coil-base/2.7.0/coil-base-2.7.0.aar \
    io/coil-kt/coil3/coil-core-android/3.7.0/coil-core-android-3.7.0.aar \
    org/jetbrains/kotlin/kotlin-stdlib/2.5.0/kotlin-stdlib-2.5.0.jar \
    org/jetbrains/kotlinx/kotlinx-coroutines-core-jvm/1.10.2/kotlinx-coroutines-core-jvm-1.10.2.jar \
    com/squareup/okio/okio-jvm/3.18.2/okio-jvm-3.18.2.jar \
    com/squareup/okhttp3/okhttp/4.12.0/okhttp-4.12.0.jar
do
    file="$cache/${artifact##*/}"
    if [[ ! -f "$file" ]]; then
        curl --fail --silent --show-error --max-time 60 "$base/$artifact" -o "$file.part"
        mv "$file.part" "$file"
    fi
done
(cd "$cache" && shasum -a 256 -c ../../verification/coil/SHA256SUMS)
temp=$(mktemp -d "$cache/run.XXXXXXXX")
trap 'rm -rf "$temp"' EXIT
common="$cache/kotlin-stdlib-2.5.0.jar:$cache/kotlinx-coroutines-core-jvm-1.10.2.jar:$cache/okio-jvm-3.18.2.jar:$cache/okhttp-4.12.0.jar:$sdk"
for version in 2 3; do
    pkg=coil
    aar=coil-base-2.7.0.aar
    if [[ $version == 3 ]]; then
        pkg=coil3
        aar=coil-core-android-3.7.0.aar
    fi
    dir="$temp/$version"
    mkdir "$dir"
    unzip -p "$cache/$aar" classes.jar > "$dir/classes.jar"
    sed "s/COIL_PACKAGE/$pkg/" CoverCache.java.in > "$dir/CoverCache.java"
    "$JAVA_HOME/bin/javac" -cp "$dir/classes.jar:$common" "$dir/CoverCache.java"
done
if [[ ${1:-benchmark} == migration ]]; then
    for writer in 2 3; do
        reader=$((5 - writer))
        data="$temp/migration-$writer"
        for phase in seed reopen probe; do
            version="$writer"
            if [[ $phase == probe ]]; then version="$reader"; fi
            dir="$temp/$version"
            "$JAVA_HOME/bin/java" -Djava.awt.headless=true -cp "$dir:$dir/classes.jar:$common" \
                CoverCache "$data" "$phase" "$version"
        done
    done
    # Both versions write independently before either reads its own data again.
    for phase in seed reopen; do
        for version in 2 3; do
            dir="$temp/$version"
            "$JAVA_HOME/bin/java" -Djava.awt.headless=true -cp "$dir:$dir/classes.jar:$common" \
                CoverCache "$temp/isolated-$version" "$phase" "$version"
        done
    done
    exit 0
fi
for round in 1 2 3 4; do
    order="2 3"
    if [[ $round == 2 || $round == 3 ]]; then order="3 2"; fi
    for version in $order; do
        dir="$temp/$version"
        for phase in seed reopen; do
            "$JAVA_HOME/bin/java" -Djava.awt.headless=true -cp "$dir:$dir/classes.jar:$common" \
                CoverCache "$dir/data-$round" "$phase" "$version"
        done
    done
done

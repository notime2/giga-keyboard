#!/usr/bin/env bash
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
if [[ $# -gt 1 || ( $# -eq 1 && "${1:-}" != --release ) ]]; then
    echo "Usage: $0 [--release]" >&2
    exit 2
fi
FLAVOR=preview
APP_ID=com.dot.gigamin.preview
if [[ "${1:-}" == --release ]]; then
    FLAVOR=release
    APP_ID=com.dot.gigamin.stable
    if [[ "${GIGA_ABIS:-arm64-v8a}" != arm64-v8a || "${GIGA_TEST_DEBUG:-0}" == 1 ]]; then
        echo "Release builds require arm64-v8a without test diagnostics." >&2
        exit 2
    fi
    RELEASE_KEY="${GIGA_RELEASE_KEYSTORE:-$HOME/Library/Application Support/GigaKeyboard/Signing/gigamin-stable.p12}"
    if [[ ! -f "$RELEASE_KEY" ]]; then
        echo "Release key not found: $RELEASE_KEY. Restore the original key; do not generate a replacement." >&2
        exit 1
    fi
    RELEASE_KEY="$(cd "$(dirname "$RELEASE_KEY")" && pwd)/$(basename "$RELEASE_KEY")"
fi
CACHE="${GIGA_BUILD_CACHE:-$ROOT/.build-cache}"
mkdir -p "$CACHE" "$ROOT/out"
CACHE="$(cd "$CACHE" && pwd)"
check() { printf '%s  %s\n' "$2" "$1" | shasum -a 256 -c >/dev/null; }
fetch() {
    local name="$1" url="$2" sha="$3"
    if ! check "$CACHE/$name" "$sha" 2>/dev/null; then
        curl --fail --silent --show-error --location --retry 2 --max-time 300 -o "$CACHE/$name.part" "$url"
        check "$CACHE/$name.part" "$sha"
        mv "$CACHE/$name.part" "$CACHE/$name"
    fi
}
TAG=https://github.com/k2-fsa/sherpa-onnx/releases/download/v2.0.3
if [[ -n "${ANDROID_HOME:-}" && -f "$ANDROID_HOME/platforms/android-35/android.jar" && -x "$ANDROID_HOME/build-tools/35.0.0/aapt2" ]]; then
    PLATFORM="$ANDROID_HOME/platforms/android-35/android.jar"
    TOOLS="$ANDROID_HOME/build-tools/35.0.0"
else
    [[ "$(uname -sm)" == 'Linux x86_64' ]] || { echo 'Install Android SDK Platform 35 and Build-Tools 35.0.0, then export ANDROID_HOME.' >&2; exit 1; }
    fetch platform.zip https://dl.google.com/android/repository/platform-35_r02.zip 0988cacad01b38a18a47bac14a0695f246bc76c1b06c0eeb8eb0dc825ab0c8e0
    fetch tools.zip https://dl.google.com/android/repository/build-tools_r35_linux.zip bd3a4966912eb8b30ed0d00b0cda6b6543b949d5ffe00bea54c04c81e1561d88
    unzip -qo "$CACHE/platform.zip" -d "$CACHE/sdk"
    unzip -qo "$CACHE/tools.zip" -d "$CACHE/sdk"
    PLATFORM="$CACHE/sdk/android-35/android.jar"
    TOOLS="$CACHE/sdk/android-15"
fi
fetch sherpa-src.tar.gz https://codeload.github.com/k2-fsa/sherpa-onnx/tar.gz/refs/tags/v2.0.3 40e2ded061e16eda9750a49d1dee78ba308d5c37fc544108d8a660611d3b4c8d
fetch sherpa-android.tar.bz2 "$TAG/sherpa-onnx-v2.0.3-android.tar.bz2" 2a30b222abae6d5cf544df4a1c27944279449c25dbb9c755097189cb45db1df0
tar xf "$CACHE/sherpa-src.tar.gz" -C "$CACHE" sherpa-onnx-2.0.3/sherpa-onnx/java-api/src/main/java sherpa-onnx-2.0.3/LICENSE
tar xf "$CACHE/sherpa-android.tar.bz2" -C "$CACHE" ./jniLibs
WORK="$(mktemp -d)"
trap 'rm -rf "$WORK"' EXIT
cd "$WORK"
mkdir -p gen classes
MAIN="$ROOT/app/src/main"
"$TOOLS/aapt2" compile --dir "$MAIN/res" -o res.zip
MANIFEST="$MAIN/AndroidManifest.xml"
if [[ "${GIGA_TEST_DEBUG:-0}" == 1 ]]; then
    [[ "${GIGA_ABIS:-arm64-v8a}" == x86_64 ]] || { echo "Test diagnostics are x86_64 only" >&2; exit 1; }
    sed 's/<application /<application android:debuggable="true" /' "$MANIFEST" > test-manifest.xml
    MANIFEST=test-manifest.xml
fi
set --
if [[ "$FLAVOR" == preview ]]; then
    "$TOOLS/aapt2" compile --dir "$ROOT/app/src/preview/res" -o preview-res.zip
    set -- -R preview-res.zip
fi
"$TOOLS/aapt2" link -I "$PLATFORM" --manifest "$MANIFEST" \
    --rename-manifest-package "$APP_ID" \
    --custom-package com.dot.gigaime --java gen -A "$MAIN/assets" \
    -0 .hextm -0 .validb -0 .hxtr -0 .capitals -0 .yo -0 .next \
    -o resources.apk res.zip "$@"
find "$MAIN/java" gen "$CACHE/sherpa-onnx-2.0.3/sherpa-onnx/java-api/src/main/java" -name '*.java' -print0 |
    xargs -0 javac --release 11 -encoding UTF-8 -classpath "$PLATFORM" -d classes
jar cf classes.jar -C classes .
"$TOOLS/d8" --release --min-api 26 --lib "$PLATFORM" --output . classes.jar
cp resources.apk unaligned.apk
mkdir -p assets/third-party
cp "$CACHE/sherpa-onnx-2.0.3/LICENSE" assets/third-party/Sherpa-ONNX-LICENSE.txt
cp "$ROOT/THIRD_PARTY.md" "$ROOT"/notices/*.txt assets/third-party/
zip -q unaligned.apk classes.dex assets/third-party/*
read -r -a abis <<< "${GIGA_ABIS:-arm64-v8a}"
for abi in "${abis[@]}"; do
    [[ "$abi" == arm64-v8a || "$abi" == x86_64 ]] || { echo "Unsupported ABI: $abi" >&2; exit 1; }
    mkdir -p "lib/$abi"
    "$ROOT/scripts/build-next.sh" "$abi" "lib/$abi"
    zip -0 -q unaligned.apk "lib/$abi/libgiga-next.so"
    for lib in libonnxruntime.so libsherpa-onnx-jni.so; do
        cp "$CACHE/jniLibs/$abi/$lib" "lib/$abi/$lib"
        zip -0 -q unaligned.apk "lib/$abi/$lib"
    done
done
"$TOOLS/zipalign" -P 16 -f 4 unaligned.apk aligned.apk
if [[ "$FLAVOR" == release ]]; then
    set +x
    if [[ -z "${GIGA_RELEASE_STORE_PASS:-}" && "$(uname -s)" == Darwin ]]; then
        GIGA_RELEASE_STORE_PASS="$(security find-generic-password -a "$(id -un)" -s com.dot.gigamin.stable.signing -w)"
    fi
    : "${GIGA_RELEASE_STORE_PASS:?Set GIGA_RELEASE_STORE_PASS or restore the release password in Keychain.}"
    export GIGA_RELEASE_STORE_PASS
    SIGNER=(--ks "$RELEASE_KEY" --ks-key-alias giga-release --ks-pass env:GIGA_RELEASE_STORE_PASS --key-pass env:GIGA_RELEASE_STORE_PASS)
else
    KEY="${GIGA_KEYSTORE:-$CACHE/preview.pkcs12}"
    if [[ ! -f "$KEY" ]]; then
        umask 077
        keytool -genkeypair -keystore "$KEY" -storetype PKCS12 -storepass android -keypass android \
            -alias giga-preview -keyalg RSA -keysize 2048 -validity 10000 -dname 'CN=GigaKeyboard Preview'
    fi
    SIGNER=(--ks "$KEY" --ks-key-alias giga-preview --ks-pass pass:android)
fi
"$TOOLS/apksigner" sign "${SIGNER[@]}" --v4-signing-enabled false --out signed.apk aligned.apk
if [[ "$FLAVOR" == release ]]; then unset GIGA_RELEASE_STORE_PASS; fi
VERIFIED="$("$TOOLS/apksigner" verify --verbose --print-certs signed.apk)"
if [[ "$FLAVOR" == release ]]; then
    RELEASE_CERT=dcc736f03552a2672a06f24a9945283226d51276d04fde6bc0c90861c6ed12fc
    if ! grep -Fxq "Signer #1 certificate SHA-256 digest: $RELEASE_CERT" <<< "$VERIFIED"; then
        echo "Release certificate mismatch. Restore the original signing key." >&2
        exit 1
    fi
fi
printf '%s\n' "$VERIFIED"
"$TOOLS/zipalign" -c -P 16 4 signed.apk
BADGING="$("$TOOLS/aapt" dump badging signed.apk)"
PACKAGE_LINE="${BADGING%%$'\n'*}"
VERSION="${PACKAGE_LINE#* versionName=\'}"
VERSION="${VERSION%%\'*}"
if [[ "$PACKAGE_LINE" != "package: name='$APP_ID' "* || ! "$VERSION" =~ ^[0-9][A-Za-z0-9._-]*$ ]]; then
    echo "Unexpected APK package or version: $PACKAGE_LINE" >&2
    exit 1
fi
SUFFIX=dev
if [[ "${GIGA_ABIS:-arm64-v8a}" == arm64-v8a ]]; then SUFFIX=arm64; fi
OUT="$ROOT/out/gigaam-keyboard-$VERSION-$FLAVOR-$SUFFIX.apk"
mv -f signed.apk "$OUT"
grep -E '(^package:|^sdkVersion:|^targetSdkVersion:|^native-code:)' <<< "$BADGING"
ls -lh "$OUT"

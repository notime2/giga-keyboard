#!/usr/bin/env bash
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
CACHE="${GIGA_BUILD_CACHE:-$ROOT/.build-cache}"
KEY="${GIGA_KEYSTORE:-$CACHE/preview.pkcs12}"
if [[ -n "${ANDROID_HOME:-}" && -f "$ANDROID_HOME/platforms/android-35/android.jar" ]]; then
  PLATFORM="$ANDROID_HOME/platforms/android-35/android.jar"; TOOLS="$ANDROID_HOME/build-tools/35.0.0"
else
  PLATFORM="$CACHE/sdk/android-35/android.jar"; TOOLS="$CACHE/sdk/android-15"
fi
WORK="$(mktemp -d)"; trap 'rm -rf "$WORK"' EXIT; cd "$WORK"
"$TOOLS/aapt2" link -I "$PLATFORM" --manifest "$ROOT/tests/fixture-manifest.xml" -o fixture.apk
mkdir classes
javac --release 11 -encoding UTF-8 -classpath "$PLATFORM" -d classes \
  "$ROOT/tests/FixtureActivity.java" "$ROOT/tests/ImeFlowTest.java" "$ROOT/tests/EditorEditTest.java" \
  "$ROOT/app/src/main/java/com/dot/gigaime/EditorEdit.java"
jar cf classes.jar -C classes .
"$TOOLS/d8" --release --min-api 26 --lib "$PLATFORM" --output . classes.jar
zip -q fixture.apk classes.dex
"$TOOLS/zipalign" -f 4 fixture.apk ready.apk
"$TOOLS/apksigner" sign --ks "$KEY" --ks-key-alias giga-preview --ks-pass pass:android \
  --v4-signing-enabled false --out "$ROOT/out/test-fixture.apk" ready.apk

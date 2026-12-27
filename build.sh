#!/usr/bin/env bash
set -euo pipefail

# Reproducible build script for YT UltraFilter (Xposed API 82 / LSPosed)
# Requires: JDK 17+, Android SDK platform 34, build-tools 35.0.0, xposed-api-82.jar
#
# Usage:
#   ANDROID_SDK=/path/to/sdk XPOSED_JAR=/path/to/api-82.jar ./build.sh
#
# Optional release signing env vars (generates a temporary local debug keystore if unset):
#   KEYSTORE_PATH=/path/to/release.jks KEYSTORE_ALIAS=alias KEYSTORE_PASS=pass KEY_PASS=pass ./build.sh

SDK="${ANDROID_SDK:?Set ANDROID_SDK to your Android SDK root}"
BT="${BUILD_TOOLS:-$SDK/build-tools/35.0.0}"
AJAR="${ANDROID_JAR:-$SDK/platforms/android-34/android.jar}"
XJAR="${XPOSED_JAR:?Set XPOSED_JAR to de.robv.android.xposed:api:82 jar}"

ROOT="$(cd "$(dirname "$0")" && pwd)"
WORK="$ROOT/build"
OUT="$WORK/YT-UltraFilter.apk"

rm -rf "$WORK"
mkdir -p "$WORK/gen" "$WORK/classes" "$WORK/dex"

"$BT/aapt2" compile --dir "$ROOT/res" -o "$WORK/res.zip"
"$BT/aapt2" link -I "$AJAR" --manifest "$ROOT/AndroidManifest.xml" \
  -A "$ROOT/assets" --java "$WORK/gen" -o "$WORK/unsigned.apk" "$WORK/res.zip" --auto-add-overlay

mapfile -t JAVA_FILES < <(find "$ROOT/src" "$WORK/gen" -name '*.java')
javac -encoding UTF-8 -source 8 -target 8 -cp "$AJAR:$XJAR" -d "$WORK/classes" "${JAVA_FILES[@]}"

mapfile -t CLASS_FILES < <(find "$WORK/classes" -name '*.class')
"$BT/d8" --min-api 26 --lib "$AJAR" --classpath "$XJAR" --output "$WORK/dex" "${CLASS_FILES[@]}"

(cd "$WORK/dex" && zip -qj "$WORK/unsigned.apk" classes.dex)
"$BT/zipalign" -f -p 4 "$WORK/unsigned.apk" "$WORK/aligned.apk"

if [[ -n "${KEYSTORE_PATH:-}" ]]; then
  KS="$KEYSTORE_PATH"
  ALIAS="${KEYSTORE_ALIAS:?Set KEYSTORE_ALIAS}"
  SPASS="${KEYSTORE_PASS:?Set KEYSTORE_PASS}"
  KPASS="${KEY_PASS:-$SPASS}"
else
  KS="$WORK/debug.jks"
  ALIAS="debug"
  SPASS="android"
  KPASS="android"
  keytool -genkeypair -keystore "$KS" -alias "$ALIAS" -keyalg RSA -keysize 2048 \
    -validity 10000 -storepass "$SPASS" -keypass "$KPASS" -dname "CN=YTUltraFilter,O=Local,C=US"
fi

"$BT/apksigner" sign --ks "$KS" --ks-key-alias "$ALIAS" \
  --ks-pass "pass:$SPASS" --key-pass "pass:$KPASS" \
  --v1-signing-enabled true --v2-signing-enabled true --v3-signing-enabled true \
  --out "$OUT" "$WORK/aligned.apk"

"$BT/apksigner" verify "$OUT"
ls -lh "$OUT"
sha256sum "$OUT"

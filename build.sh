#!/usr/bin/env bash
set -euo pipefail

DIR="$(cd "$(dirname "$0")" && pwd)"
: "${ANDROID_HOME:?Set ANDROID_HOME before running build.sh}"
BUILD_TOOLS="${BUILD_TOOLS:-$ANDROID_HOME/build-tools/36.0.0}"
if [ -z "${ANDROID_JAR:-}" ]; then
  for p in android-36 android-37.1 android-37.0 android-35; do
    if [ -f "$ANDROID_HOME/platforms/$p/android.jar" ]; then
      ANDROID_JAR="$ANDROID_HOME/platforms/$p/android.jar"
      break
    fi
  done
fi
: "${ANDROID_JAR:?No compatible android.jar found under $ANDROID_HOME/platforms}"
KEYSTORE="${KEYSTORE:-${ANDROID_USER_HOME:-$HOME/.android}/debug.keystore}"
KEY_ALIAS="${KEY_ALIAS:-androiddebugkey}"
KEYSTORE_PASS="${KEYSTORE_PASS:-android}"
KEY_PASS="${KEY_PASS:-$KEYSTORE_PASS}"
BUILD="$DIR/build"

rm -rf "$BUILD"
mkdir -p "$BUILD/stub-classes" "$BUILD/classes" "$BUILD/test-classes" "$BUILD/dex" "$BUILD/res-flat"

# 1. Compile compileOnly Xposed API stubs (not included in DEX)
javac --release 11 \
  -cp "$ANDROID_JAR" \
  -d "$BUILD/stub-classes" \
  $(find "$DIR/stub" -name '*.java')

# 2. Compile module classes against android.jar + Xposed stubs
javac --release 11 \
  -cp "$ANDROID_JAR:$BUILD/stub-classes" \
  -d "$BUILD/classes" \
  $(find "$DIR/src" -name '*.java')

# 3. Run host JVM self-check tests
javac --release 11 \
  -cp "$BUILD/classes" \
  -d "$BUILD/test-classes" \
  $(find "$DIR/test" -name '*.java')
java -ea -cp "$BUILD/classes:$BUILD/test-classes" dev.coolcos.xposed.lockscreen.WpLockLogicTest

# 4. Dex module classes only
"$BUILD_TOOLS/d8" \
  --min-api 33 \
  --lib "$ANDROID_JAR" \
  --output "$BUILD/dex" \
  $(find "$BUILD/classes" -name '*.class')

# 5. Compile & link resources + AndroidManifest + assets
"$BUILD_TOOLS/aapt2" compile --dir "$DIR/res" -o "$BUILD/res-flat/res.zip"
"$BUILD_TOOLS/aapt2" link \
  -I "$ANDROID_JAR" \
  --manifest "$DIR/AndroidManifest.xml" \
  -A "$DIR/assets" \
  -o "$BUILD/unaligned.apk" \
  "$BUILD/res-flat/res.zip"

# 6. Add classes.dex to APK
python3 - "$BUILD/unaligned.apk" "$BUILD/dex/classes.dex" <<'PY'
import sys, zipfile
with zipfile.ZipFile(sys.argv[1], "a", compression=zipfile.ZIP_DEFLATED) as z:
    z.write(sys.argv[2], "classes.dex")
PY

# 7. Align and sign APK (passwords passed via env so they never appear in argv)
"$BUILD_TOOLS/zipalign" -f 4 "$BUILD/unaligned.apk" "$BUILD/aligned.apk"
KEYSTORE_PASS="$KEYSTORE_PASS" KEY_PASS="$KEY_PASS" \
"$BUILD_TOOLS/apksigner" sign \
  --ks "$KEYSTORE" \
  --ks-key-alias "$KEY_ALIAS" \
  --ks-pass env:KEYSTORE_PASS \
  --key-pass env:KEY_PASS \
  --out "$BUILD/coolcos.apk" \
  "$BUILD/aligned.apk"

ls -lh "$BUILD/coolcos.apk"

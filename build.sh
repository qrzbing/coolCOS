#!/usr/bin/env bash
set -euo pipefail

DIR="$(cd "$(dirname "$0")" && pwd)"
: "${ANDROID_HOME:?Set ANDROID_HOME before running build.sh}"
BUILD_TOOLS="${BUILD_TOOLS:-$ANDROID_HOME/build-tools/36.0.0}"
ANDROID_JAR="${ANDROID_JAR:-$ANDROID_HOME/platforms/android-37.1/android.jar}"
KEYSTORE="${KEYSTORE:-${ANDROID_USER_HOME:-$HOME/.android}/debug.keystore}"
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

# 7. Align and sign APK
"$BUILD_TOOLS/zipalign" -f 4 "$BUILD/unaligned.apk" "$BUILD/aligned.apk"
"$BUILD_TOOLS/apksigner" sign \
  --ks "$KEYSTORE" \
  --ks-key-alias androiddebugkey \
  --ks-pass pass:android \
  --key-pass pass:android \
  --out "$BUILD/coolcos.apk" \
  "$BUILD/aligned.apk"

ls -lh "$BUILD/coolcos.apk"

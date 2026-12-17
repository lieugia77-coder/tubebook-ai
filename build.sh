#!/usr/bin/env bash
set -euo pipefail

PROJECT_ROOT="$(cd "$(dirname "$0")" && pwd)"
PREFIX_DIR="${PREFIX:-/data/user/0/com.agy/files/usr}"
ANDROID_JAR="$PREFIX_DIR/share/java/android.jar"
FRAMEWORK_RES="$ANDROID_JAR"
if ! unzip -l "$ANDROID_JAR" 2>/dev/null | grep -q "resources.arsc"; then
    if [ -r "/system/framework/framework-res.apk" ]; then
        FRAMEWORK_RES="/system/framework/framework-res.apk"
    fi
fi

JAVA_HOME_DIR="${JAVA_HOME:-$PREFIX_DIR/lib/jvm/java-17-openjdk}"
if [ ! -x "$JAVA_HOME_DIR/bin/javac" ]; then
    JAVA_HOME_DIR="$PREFIX_DIR/lib/jvm/java-21-openjdk"
fi

JAVA="$JAVA_HOME_DIR/bin/java"
JAVAC="$JAVA_HOME_DIR/bin/javac"
KEYTOOL="$JAVA_HOME_DIR/bin/keytool"
D8_JAR="$PREFIX_DIR/share/java/d8.jar"
APKSIGNER_JAR="$PREFIX_DIR/share/java/apksigner.jar"

BUILD_DIR="$PROJECT_ROOT/build"
GEN_DIR="$BUILD_DIR/gen"
CLASSES_DIR="$BUILD_DIR/classes"
DEX_DIR="$BUILD_DIR/dex"
KEYSTORE="$PROJECT_ROOT/tubebook-release.jks"
FINAL_APK="$BUILD_DIR/TubeBookAI.apk"

echo "==> Cleaning build directory..."
rm -rf "$BUILD_DIR"
mkdir -p "$GEN_DIR" "$CLASSES_DIR" "$DEX_DIR"

echo "==> [1/6] Compiling resources with aapt2..."
aapt2 compile --dir "$PROJECT_ROOT/res" -o "$BUILD_DIR/res.zip"

echo "==> [2/6] Linking resources & generating R.java..."
aapt2 link \
    -I "$FRAMEWORK_RES" \
    --manifest "$PROJECT_ROOT/AndroidManifest.xml" \
    --java "$GEN_DIR" \
    --min-sdk-version 24 \
    --target-sdk-version 28 \
    --version-code 13 \
    --version-name "1.2.6" \
    -o "$BUILD_DIR/app-unaligned.apk" \
    "$BUILD_DIR/res.zip"

echo "==> [3/6] Compiling Java sources..."
JAVA_FILES=()
while IFS= read -r f; do
    JAVA_FILES+=("$f")
done < <(find "$GEN_DIR" "$PROJECT_ROOT/src" -name "*.java" | sort)

"$JAVAC" \
    -source 11 -target 11 \
    -encoding UTF-8 \
    -classpath "$ANDROID_JAR" \
    -d "$CLASSES_DIR" \
    "${JAVA_FILES[@]}"

echo "==> [4/6] Converting bytecode to DEX with d8..."
CLASS_FILES=()
while IFS= read -r f; do
    CLASS_FILES+=("$f")
done < <(find "$CLASSES_DIR" -name "*.class" | sort)

"$JAVA" -Xmx512m -cp "$D8_JAR" com.android.tools.r8.D8 \
    --min-api 24 \
    --lib "$ANDROID_JAR" \
    --output "$DEX_DIR" \
    "${CLASS_FILES[@]}"

echo "==> [5/6] Packaging classes.dex & aligning APK..."
python3 - "$BUILD_DIR/app-unaligned.apk" "$DEX_DIR/classes.dex" <<'PYEOF'
import sys, zipfile
apk_path, dex_path = sys.argv[1], sys.argv[2]
with zipfile.ZipFile(apk_path, 'a', compression=zipfile.ZIP_DEFLATED) as zf:
    zf.write(dex_path, arcname='classes.dex')
PYEOF

zipalign -f -p 4 "$BUILD_DIR/app-unaligned.apk" "$BUILD_DIR/app-aligned.apk"

echo "==> [6/6] Signing APK with apksigner..."
if [ ! -f "$KEYSTORE" ]; then
    "$KEYTOOL" -genkeypair \
        -keystore "$KEYSTORE" \
        -storepass "tubebook123" \
        -keypass "tubebook123" \
        -alias "tubebook" \
        -keyalg RSA \
        -keysize 2048 \
        -validity 10000 \
        -dname "CN=TubeBook AI, OU=Android, O=TubeBook, L=Hanoi, C=VN" >/dev/null 2>&1
fi

"$JAVA" -Xmx256m -jar "$APKSIGNER_JAR" sign \
    --ks "$KEYSTORE" \
    --ks-key-alias "tubebook" \
    --ks-pass "pass:tubebook123" \
    --key-pass "pass:tubebook123" \
    --out "$FINAL_APK" \
    "$BUILD_DIR/app-aligned.apk"

"$JAVA" -Xmx256m -jar "$APKSIGNER_JAR" verify --print-certs "$FINAL_APK"

if [ -d "/storage/emulated/0/Download" ] && [ -w "/storage/emulated/0/Download" ]; then
    cp "$FINAL_APK" "/storage/emulated/0/Download/TubeBookAI.apk"
    echo "==> Copied APK to /storage/emulated/0/Download/TubeBookAI.apk"
fi

echo ""
echo "✅ BUILD SUCCESS: $FINAL_APK"
ls -lh "$FINAL_APK"

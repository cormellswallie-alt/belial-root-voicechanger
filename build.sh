#!/usr/bin/env bash
set -euo pipefail

PROJ="$(cd "$(dirname "$0")" && pwd)"
BUILD="$PROJ/build"
OUT_APK="${OUT_APK:-$PROJ/BelialRootVoiceChanger_v5.0.apk}"

rm -rf "$BUILD"
mkdir -p "$BUILD/classes" "$BUILD/app_classes" "$BUILD/dex"

# Auto-detect build mode: Standard Android SDK (preferred, used in GitHub Actions) vs Legacy TOOLS_DIR
SDK_ROOT="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}"
if [ -n "$SDK_ROOT" ] && [ -d "$SDK_ROOT/platforms" ] && [ -d "$SDK_ROOT/build-tools" ]; then
    ANDROID_JAR=""
    for api in 34 35 36 33; do
        if [ -f "$SDK_ROOT/platforms/android-$api/android.jar" ]; then
            ANDROID_JAR="$SDK_ROOT/platforms/android-$api/android.jar"
            break
        fi
    done
    if [ -z "$ANDROID_JAR" ]; then
        ANDROID_JAR="$(find "$SDK_ROOT/platforms" -maxdepth 2 -name android.jar | sort -V | tail -n 1)"
    fi
    BUILD_TOOLS="$(find "$SDK_ROOT/build-tools" -mindepth 1 -maxdepth 1 -type d | sort -V | tail -n 1)"

    echo "=== Building with Android SDK ==="
    echo "ANDROID_JAR : $ANDROID_JAR"
    echo "BUILD_TOOLS : $BUILD_TOOLS"

    echo "[1/5] Compiling Java sources (Java 11)..."
    find "$PROJ/src" -name "*.java" | sort > "$BUILD/sources.txt"
    javac -encoding UTF-8 -source 11 -target 11 -cp "$ANDROID_JAR" -d "$BUILD/classes" @"$BUILD/sources.txt"

    echo "[2/5] Converting bytecode to classes.dex with D8..."
    cp -r "$BUILD/classes/com" "$BUILD/app_classes/"
    (cd "$BUILD/app_classes" && jar cf "$BUILD/app_classes.jar" com/)
    (cd "$BUILD/classes" && jar cf "$BUILD/xposed_stub.jar" de/)

    "$BUILD_TOOLS/d8" \
        --release \
        --min-api 24 \
        --lib "$ANDROID_JAR" \
        --classpath "$BUILD/xposed_stub.jar" \
        --output "$BUILD/dex" \
        "$BUILD/app_classes.jar"

    echo "[3/5] Compiling & linking resources with AAPT2..."
    mkdir -p "$BUILD/aapt2_res"
    cp -r "$PROJ/apk_template/resources/package_1/res/"* "$BUILD/aapt2_res/"
    rm -f "$BUILD/aapt2_res/values/public.xml"

    "$BUILD_TOOLS/aapt2" compile --dir "$BUILD/aapt2_res" -o "$BUILD/res.zip"
    "$BUILD_TOOLS/aapt2" link \
        -I "$ANDROID_JAR" \
        --manifest "$PROJ/apk_template/AndroidManifest.xml" \
        -A "$PROJ/apk_template/root/assets" \
        -o "$BUILD/base.apk" \
        "$BUILD/res.zip"

    echo "[4/5] Adding classes.dex & running zipalign..."
    zip -j -q "$BUILD/base.apk" "$BUILD/dex/classes.dex"
    "$BUILD_TOOLS/zipalign" -f 4 "$BUILD/base.apk" "$BUILD/aligned.apk"

    echo "[5/5] Signing APK (v1 + v2 + v3)..."
    KEYSTORE="${KEYSTORE_PATH:-$BUILD/belial-debug.keystore}"
    if [ ! -f "$KEYSTORE" ]; then
        keytool -genkeypair -noprompt \
            -keystore "$KEYSTORE" \
            -storepass "${KEYSTORE_PASS:-android}" \
            -alias "${KEY_ALIAS:-belial}" \
            -keypass "${KEY_PASS:-android}" \
            -keyalg RSA \
            -keysize 2048 \
            -validity 10000 \
            -dname "CN=BelialVoiceChanger, OU=Android, O=Belial, L=CN, ST=CN, C=CN"
    fi

    "$BUILD_TOOLS/apksigner" sign \
        --ks "$KEYSTORE" \
        --ks-key-alias "${KEY_ALIAS:-belial}" \
        --ks-pass "pass:${KEYSTORE_PASS:-android}" \
        --key-pass "pass:${KEY_PASS:-android}" \
        --v1-signing-enabled true \
        --v2-signing-enabled true \
        --v3-signing-enabled true \
        --out "$OUT_APK" \
        "$BUILD/aligned.apk"

    "$BUILD_TOOLS/apksigner" verify --verbose "$OUT_APK"
    echo "Done! Output APK: $OUT_APK"
    exit 0
fi

# Legacy standalone TOOLS_DIR fallback (javac + r8.jar + ARSCLib.jar + uber-apk-signer.jar)
TOOLS="${TOOLS_DIR:-/var/minis/workspace/tools}"
mkdir -p "$PROJ/apk_template/dex"

echo "=== Building with legacy TOOLS_DIR ($TOOLS) ==="
echo "[1/4] Compiling Java sources..."
find "$PROJ/src" -name "*.java" | sort > "$BUILD/sources.txt"
javac -encoding UTF-8 -source 11 -target 11 -cp "$TOOLS/android.jar" -d "$BUILD/classes" @"$BUILD/sources.txt"

echo "[2/4] Converting bytecode to classes.dex with D8..."
cp -r "$BUILD/classes/com" "$BUILD/app_classes/"
(cd "$BUILD/app_classes" && jar cf "$BUILD/app_classes.jar" com/)
(cd "$BUILD/classes" && jar cf "$BUILD/xposed_stub.jar" de/)

rm -f "$PROJ/apk_template/dex/classes.dex"
java -cp "$TOOLS/r8.jar" com.android.tools.r8.D8 \
    --min-api 24 \
    --lib "$TOOLS/android.jar" \
    --classpath "$BUILD/xposed_stub.jar" \
    --output "$PROJ/apk_template/dex" \
    "$BUILD/app_classes.jar"

echo "[3/4] Packaging resources.arsc and AndroidManifest.xml via ARSCLib..."
java -cp "$TOOLS:$TOOLS/ARSCLib.jar" TestArscBuild \
    "$PROJ/apk_template" \
    "$BUILD/BelialVoiceChanger-unsigned.apk"

echo "[4/4] Signing APK (v1 + v2 + v3)..."
java -jar "$TOOLS/uber-apk-signer.jar" \
    --apks "$BUILD/BelialVoiceChanger-unsigned.apk" \
    --out "$BUILD" \
    --skipZipAlign

cp "$BUILD/BelialVoiceChanger-debugSigned.apk" "$OUT_APK"
echo "Done! Output APK: $OUT_APK"

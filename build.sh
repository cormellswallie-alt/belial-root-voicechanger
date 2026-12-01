#!/bin/sh
set -e

PROJ="$(cd "$(dirname "$0")" && pwd)"
TOOLS="${TOOLS_DIR:-/var/minis/workspace/tools}"
BUILD="$PROJ/build"

mkdir -p "$BUILD/classes" "$BUILD/app_classes" "$PROJ/apk_template/dex"

echo "[1/4] Compiling Java sources..."
find "$PROJ/src" -name "*.java" > "$BUILD/sources.txt"
javac -source 11 -target 11 -cp "$TOOLS/android.jar" -d "$BUILD/classes" @"$BUILD/sources.txt"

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

cp "$BUILD/BelialVoiceChanger-debugSigned.apk" "$PROJ/BelialRootVoiceChanger_v4.0.apk"
echo "Done! Output APK: $PROJ/BelialRootVoiceChanger_v4.0.apk"

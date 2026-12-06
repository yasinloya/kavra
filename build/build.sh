#!/data/data/ai.antigem/files/usr/bin/bash
# Kavra APK build pipeline (aarch64/Termux, no Gradle)
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
# Local signing secrets stay out of the public repo.
if [ -f "$ROOT/build/local.env" ]; then
  . "$ROOT/build/local.env"
fi
STORE_PASS="${KAVRA_STORE_PASS:-change-me}"
KEY_PASS="${KAVRA_KEY_PASS:-$STORE_PASS}"
SDK="$HOME/android-sdk"
AJAR="$SDK/platforms/android-35/android.jar"
APP="$ROOT/app"
BUILD="$ROOT/build/out"
PKG="com.kavra.app"
NAME="kavra"

echo "==> temizlik"
rm -rf "$BUILD"
mkdir -p "$BUILD/gen" "$BUILD/classes" "$BUILD/dex"

echo "==> aapt2 compile"
aapt2 compile --dir "$APP/res" -o "$BUILD/res.zip"

echo "==> aapt2 link"
aapt2 link \
  -o "$BUILD/base.apk" \
  -I "$AJAR" \
  --manifest "$APP/AndroidManifest.xml" \
  --java "$BUILD/gen" \
  --min-sdk-version 26 \
  --target-sdk-version 35 \
  --version-code 17 \
  --version-name "0.9.2" \
  "$BUILD/res.zip"

echo "==> R.java derleme"
javac -source 17 -target 17 -d "$BUILD/classes" -classpath "$AJAR" \
  "$BUILD/gen/com/kavra/app/R.java" 2>/dev/null

echo "==> Kotlin derleme"
kotlinc -classpath "$AJAR:$BUILD/classes" -include-runtime \
  -d "$BUILD/kotlin.jar" $(find "$APP/src/com/kavra/app" -name '*.kt') 2>&1 | grep -v 'jansi' || true

echo "==> d8"
jar cf "$BUILD/rjava.jar" -C "$BUILD/classes" .
d8 --lib "$AJAR" --min-api 26 --output "$BUILD/dex" \
  "$BUILD/rjava.jar" "$BUILD/kotlin.jar"

echo "==> dex paketle"
cp "$BUILD/base.apk" "$BUILD/$NAME-unsigned.apk"
( cd "$BUILD/dex" && zip -q -X "$BUILD/$NAME-unsigned.apk" classes.dex )

echo "==> yerel kütüphaneler"
JNI="$APP/src/main/jniLibs/arm64-v8a"
if [ ! -f "$JNI/libkavra.so" ]; then
  echo "libkavra.so yok, motor derleniyor…"
  bash "$ROOT/build/build-engine.sh"
fi
mkdir -p "$BUILD/lib/arm64-v8a"
cp "$JNI"/*.so "$BUILD/lib/arm64-v8a/"
( cd "$BUILD" && zip -q -X -r "$BUILD/$NAME-unsigned.apk" lib )

echo "==> imzalama"
if [ ! -f "$ROOT/build/kavra.keystore" ]; then
  keytool -genkeypair -v -keystore "$ROOT/build/kavra.keystore" \
    -alias kavra -keyalg RSA -keysize 2048 -validity 10000 \
    -storepass "$STORE_PASS" -keypass "$KEY_PASS" \
    -dname "CN=Kavra, OU=Kavra, O=Kavra, L=, ST=, C=TR" >/dev/null 2>&1
fi

apksigner sign \
  --ks "$ROOT/build/kavra.keystore" \
  --ks-pass "pass:$STORE_PASS" \
  --key-pass "pass:$KEY_PASS" \
  --out "$ROOT/build/$NAME-0.9.2.apk" \
  "$BUILD/$NAME-unsigned.apk"

apksigner verify --print-certs "$ROOT/build/$NAME-0.9.2.apk" | head -5

echo "==> bitti"
ls -lh "$ROOT/build/$NAME-0.9.2.apk"

#!/data/data/ai.antigem/files/usr/bin/bash
# Build libkavra.so (llama.cpp JNI) for arm64-v8a
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
NDK="$PREFIX/var/lib/proot-distro/containers/ubuntu/rootfs/root/android-sdk/ndk/28.2.13676358"
SYS="$NDK/toolchains/llvm/prebuilt/linux-x86_64/sysroot"
LLAMA="$ROOT/engine/llama.cpp"
OUT="$ROOT/app/src/main/jniLibs/arm64-v8a"

mkdir -p "$OUT"

TARGET="--target=aarch64-linux-android26 --sysroot=$SYS"

clang++ $TARGET -std=c++17 -O3 -fPIC -shared \
  -DGGML_USE_CPU -DLLAMA_SHARED_LIBS \
  -I"$LLAMA/include" -I"$LLAMA/ggml/include" \
  -I"$SYS/usr/include" \
  "$ROOT/app/src/com/kavra/app/kavra_engine.cpp" \
  "$ROOT/build/llama/src/libllama.a" \
  "$ROOT/build/llama/ggml/src/libggml.a" \
  "$ROOT/build/llama/ggml/src/libggml-cpu.a" \
  "$ROOT/build/llama/ggml/src/libggml-base.a" \
  -Wl,--gc-sections -Wl,-z,max-page-size=16384 \
  -L"$SYS/../lib/clang/19/lib/linux/aarch64" -L"$SYS/usr/lib/aarch64-linux-android/26" -L"$SYS/usr/lib/aarch64-linux-android" -lc++_shared \
  -llog -landroid -ldl -lm -pthread \
  -o "$OUT/libkavra.so"

cp "$SYS/usr/lib/aarch64-linux-android/libc++_shared.so" "$OUT/libc++_shared.so"

echo "==> libkavra.so"
ls -lh "$OUT/libkavra.so"
llvm-readelf -d "$OUT/libkavra.so" 2>/dev/null | grep NEEDED || true

#!/usr/bin/env bash
# Cross-compiles llama.cpp's llama-server for arm64 Android phones (Cortex-A78 class:
# dotprod + fp16, no i8mm) and drops it into the app as a "native library" so Android
# lets the app execute it.
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
SDK="${ANDROID_HOME:-$HOME/Library/Android/sdk}"
NDK="${ANDROID_NDK:-$(ls -d "$SDK"/ndk/* | sort -V | tail -1)}"
CMAKE_BIN="$(ls -d "$SDK"/cmake/*/bin | sort -V | tail -1)"
ARCH="${TOKENCAST_ARM_ARCH:-armv8.2-a+dotprod+fp16}"
BUILD="$ROOT/build-android"

export PATH="$CMAKE_BIN:$PATH"
cmake -S "$ROOT/llama.cpp" -B "$BUILD" -G Ninja \
  -DCMAKE_TOOLCHAIN_FILE="$NDK/build/cmake/android.toolchain.cmake" \
  -DANDROID_ABI=arm64-v8a -DANDROID_PLATFORM=android-28 -DANDROID_STL=c++_static \
  -DCMAKE_BUILD_TYPE=Release -DBUILD_SHARED_LIBS=OFF \
  -DGGML_NATIVE=OFF -DGGML_CPU_ARM_ARCH="$ARCH" \
  -DGGML_OPENMP=OFF -DGGML_LLAMAFILE=OFF \
  -DLLAMA_OPENSSL=OFF -DLLAMA_BUILD_TESTS=OFF -DLLAMA_BUILD_EXAMPLES=OFF \
  -DLLAMA_USE_PREBUILT_UI=OFF -DLLAMA_BUILD_UI=OFF
cmake --build "$BUILD" --config Release -j "$(sysctl -n hw.ncpu)" --target llama-server llama-bench

OUT="$ROOT/android/app/src/main/jniLibs/arm64-v8a"
mkdir -p "$OUT"
"$NDK"/toolchains/llvm/prebuilt/*/bin/llvm-strip -o "$OUT/libllama_server.so" "$BUILD/bin/llama-server"
"$NDK"/toolchains/llvm/prebuilt/*/bin/llvm-strip -o "$OUT/libllama_bench.so" "$BUILD/bin/llama-bench"
ls -lh "$OUT"

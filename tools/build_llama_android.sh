#!/usr/bin/env bash
# 编译 llama.cpp（arm64-v8a）并产出 libshadow_llama.so 及依赖。
# 前置：Android NDK 27、CMake 3.22、llama.cpp 源码解压到 .llama-src/llama.cpp-master。
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
NDK="${ANDROID_NDK_HOME:-/workspace/.android-sdk/ndk/27.0.12077973}"
SRC="$ROOT/.llama-src/llama.cpp-master"
BUILD=/tmp/llama-build
JNI_BUILD=/tmp/llama-jni-build
OUT="$ROOT/app/src/main/jniLibs/arm64-v8a"

cmake -S "$SRC" -B "$BUILD" \
  -DCMAKE_TOOLCHAIN_FILE="$NDK/build/cmake/android.toolchain.cmake" \
  -DANDROID_ABI=arm64-v8a -DANDROID_PLATFORM=android-24 \
  -DCMAKE_BUILD_TYPE=Release -DBUILD_SHARED_LIBS=ON \
  -DLLAMA_BUILD_TESTS=OFF -DLLAMA_BUILD_EXAMPLES=OFF \
  -DLLAMA_BUILD_TOOLS=OFF -DLLAMA_BUILD_SERVER=OFF \
  -DLLAMA_CURL=OFF -DGGML_OPENMP=OFF -DGGML_NATIVE=OFF
cmake --build "$BUILD" -j8 --target llama

cmake -S /tmp/llama-jni -B "$JNI_BUILD" \
  -DCMAKE_TOOLCHAIN_FILE="$NDK/build/cmake/android.toolchain.cmake" \
  -DANDROID_ABI=arm64-v8a -DANDROID_PLATFORM=android-24 \
  -DCMAKE_BUILD_TYPE=Release -DANDROID_STL=c++_shared \
  -DLLAMA_SRC="$SRC" -DLLAMA_LIB="$BUILD/bin"
cmake --build "$JNI_BUILD" -j8

mkdir -p "$OUT"
cp "$JNI_BUILD/libshadow_llama.so" "$BUILD/bin/libllama.so" \
   "$BUILD/bin/libggml.so" "$BUILD/bin/libggml-base.so" \
   "$BUILD/bin/libggml-cpu.so" "$OUT/"
cp "$NDK/toolchains/llvm/prebuilt/linux-x86_64/sysroot/usr/lib/aarch64-linux-android/libc++_shared.so" "$OUT/"
"$NDK/toolchains/llvm/prebuilt/linux-x86_64/bin/llvm-strip" --strip-unneeded "$OUT"/*.so
echo "完成：$OUT"

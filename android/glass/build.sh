#!/usr/bin/env bash
# Builds libkavglass.so for Kav's two ABIs into app/src/main/jniLibs. Needs CMake, Ninja (or GENERATOR=<another>) and the
# Android NDK. Kav's own build doesn't run this: it packs the libraries it made, so building Kav needs no NDK.
#   ANDROID_NDK_HOME=<ndk> android/glass/build.sh
set -euo pipefail
NDK=${ANDROID_NDK_HOME:?ANDROID_NDK_HOME=<the Android NDK>}
HERE=$(cd "$(dirname "$0")" && pwd)
WORK=${WORK:-$(mktemp -d)}
for abi in arm64-v8a x86_64; do
  cmake -G "${GENERATOR:-Ninja}" -S "$HERE" -B "$WORK/build-$abi" -DCMAKE_BUILD_TYPE=Release \
    -DCMAKE_TOOLCHAIN_FILE="$NDK/build/cmake/android.toolchain.cmake" -DANDROID_ABI=$abi -DANDROID_PLATFORM=android-26 \
    -DANDROID_STL=c++_static -DANDROID_SUPPORT_FLEXIBLE_PAGE_SIZES=ON >/dev/null
  cmake --build "$WORK/build-$abi" --target kavglass
  mkdir -p "$HERE/../app/src/main/jniLibs/$abi"
  "$NDK/toolchains/llvm/prebuilt/linux-x86_64/bin/llvm-strip" --strip-unneeded -o "$HERE/../app/src/main/jniLibs/$abi/libkavglass.so" "$WORK/build-$abi/libkavglass.so"
done

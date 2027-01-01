#!/usr/bin/env bash
# Builds libkavmap.so, Kav's map (src/), for Kav's two ABIs into app/src/main/jniLibs. Needs a C compiler, rustup, which gets the Rust in
# rust-toolchain.toml, and the Android NDK r28c. Kav's own build doesn't run this: it packs the libraries it made, so
# building Kav needs neither. The same source gives the same files anywhere: after a run, git status shows no change.
#   ANDROID_NDK_HOME=<ndk> android/map/build.sh
set -euo pipefail
NDK=${ANDROID_NDK_HOME:?ANDROID_NDK_HOME=<the Android NDK r28c>}
grep -q '= 28\.2\.13676358$' "$NDK/source.properties" || { echo "This needs the NDK r28c (28.2.13676358): another one gives another file." >&2; exit 1; }
HERE=$(cd "$(dirname "$0")" && pwd)
WORK=${WORK:-$(mktemp -d)}
BIN=$NDK/toolchains/llvm/prebuilt/linux-x86_64/bin
cd "$HERE"
# No folder names of this computer in it, and pages of 16 KB, as Android 15 and later phones may use.
export CARGO_ENCODED_RUSTFLAGS=$(printf '%s\x1f' "--remap-path-prefix=$HERE=map" "--remap-path-prefix=${CARGO_HOME:-$HOME/.cargo}=cargo" \
  "--remap-path-prefix=$(rustc --print sysroot)=rust")-Clink-arg=-Wl,-z,max-page-size=16384
export CARGO_TARGET_AARCH64_LINUX_ANDROID_LINKER=$BIN/aarch64-linux-android26-clang CARGO_TARGET_X86_64_LINUX_ANDROID_LINKER=$BIN/x86_64-linux-android26-clang
for abi in arm64-v8a:aarch64 x86_64:x86_64; do
  target=${abi#*:}-linux-android; to=$HERE/../app/src/main/jniLibs/${abi%:*}
  cargo build --release --lib --locked --target "$target" --target-dir "$WORK"
  mkdir -p "$to"
  "$BIN/llvm-strip" --strip-unneeded -o "$to/libkavmap.so" "$WORK/$target/release/libkavmap.so"
done

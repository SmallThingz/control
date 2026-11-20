#!/bin/sh
set -eu

crate=$(CDPATH= cd -- "$(dirname -- "$0")" && pwd)
out=${1:?pass the generated JNI directory}
ndk=${2:?pass the selected Android NDK directory}
case $(uname -s) in
    Linux) host=linux-x86_64 ;;
    Darwin) host=darwin-x86_64 ;;
    *) echo 'Use an Android NDK for Linux or macOS.' >&2; exit 1 ;;
esac
tools="$ndk/toolchains/llvm/prebuilt/$host/bin"
export CARGO_TARGET_AARCH64_LINUX_ANDROID_LINKER="$tools/aarch64-linux-android28-clang"
export CC_aarch64_linux_android="$CARGO_TARGET_AARCH64_LINUX_ANDROID_LINKER"
export AR_aarch64_linux_android="$tools/llvm-ar"
export CARGO_TARGET_DIR="${CARGO_TARGET_DIR:-$crate/../../app/build/native/phone-bridge}"
test -x "$CARGO_TARGET_AARCH64_LINUX_ANDROID_LINKER"
cargo rustc --manifest-path "$crate/Cargo.toml" --locked --release --target aarch64-linux-android --no-default-features --lib -- -C link-arg=-Wl,-z,max-page-size=16384
mkdir -p "$out/arm64-v8a"
temp=$(mktemp "$out/arm64-v8a/.phone-bridge.XXXXXX")
trap 'rm -f "$temp"' EXIT
"$tools/llvm-strip" --strip-unneeded -o "$temp" "$CARGO_TARGET_DIR/aarch64-linux-android/release/libphone_bridge.so"
chmod 644 "$temp"
mv "$temp" "$out/arm64-v8a/libphone_bridge.so"

cargo rustc --manifest-path "$crate/Cargo.toml" --locked --release --target aarch64-linux-android --no-default-features --bin phone-files -- -C link-arg=-Wl,-z,max-page-size=16384
temp=$(mktemp "$out/arm64-v8a/.rc-files.XXXXXX")
"$tools/llvm-strip" --strip-unneeded -o "$temp" "$CARGO_TARGET_DIR/aarch64-linux-android/release/phone-files"
chmod 644 "$temp"
mv "$temp" "$out/arm64-v8a/librc_files.so"

cargo rustc --manifest-path "$crate/Cargo.toml" --locked --release --target aarch64-linux-android --no-default-features --bin phone-run -- -C link-arg=-Wl,-z,max-page-size=16384
temp=$(mktemp "$out/arm64-v8a/.rc-run.XXXXXX")
"$tools/llvm-strip" --strip-unneeded -o "$temp" "$CARGO_TARGET_DIR/aarch64-linux-android/release/phone-run"
chmod 644 "$temp"
mv "$temp" "$out/arm64-v8a/librc_run.so"

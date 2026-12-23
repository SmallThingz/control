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
export CLANG_PATH="${CLANG_PATH:-$tools/clang}"
if [ -f "$tools/../lib/libclang.so" ]; then export LIBCLANG_PATH="${LIBCLANG_PATH:-$tools/../lib}"; fi
# Host libclang parses QuickJS headers for the same Android ABI and API as cc.
export BINDGEN_EXTRA_CLANG_ARGS_aarch64_linux_android="--target=aarch64-linux-android28 --sysroot='$tools/../sysroot' -resource-dir='$("$tools/clang" -print-resource-dir)' ${BINDGEN_EXTRA_CLANG_ARGS_aarch64_linux_android:-}"
export CARGO_TARGET_DIR="${CARGO_TARGET_DIR:-$crate/../../app/build/native/phone-bridge}"
test -x "$CARGO_TARGET_AARCH64_LINUX_ANDROID_LINKER"
if [ -n "${READELF:-}" ]; then
    readelf=$READELF
else
    readelf="$tools/llvm-readelf"
    if [ ! -x "$readelf" ]; then
        readelf=$(command -v readelf) || { echo 'An ELF reader is required to verify Android alignment.' >&2; exit 1; }
    fi
fi
"$readelf" --version >/dev/null || { echo 'The selected ELF reader cannot run.' >&2; exit 1; }

check_alignment() {
    headers=$("$readelf" -lW "$1") || return 1
    loads=$(printf '%s\n' "$headers" | awk '$1 == "LOAD" { print $2, $3, $NF }') || return 1
    [ -n "$loads" ] || { echo 'Native output has no LOAD segments.' >&2; return 1; }
    printf '%s\n' "$loads" | while read -r offset address alignment; do
        for value in "$offset" "$address" "$alignment"; do
            digits=${value#0x}
            [ "$digits" != "$value" ] && [ -n "$digits" ] || exit 1
            case "$digits" in *[!0-9a-fA-F]*) exit 1 ;; esac
        done
        [ "$((alignment))" -ge 16384 ] &&
            [ "$((alignment & (alignment - 1)))" -eq 0 ] &&
            [ "$((offset % 16384))" -eq "$((address % 16384))" ] || {
                echo 'Native output does not support 16 KiB page alignment.' >&2
                exit 1
            }
    done
}

cargo build --manifest-path "$crate/Cargo.toml" --locked --release --target aarch64-linux-android --no-default-features --lib --bin phone-files --bin phone-run
mkdir -p "$out/arm64-v8a"
temp=$(mktemp "$out/arm64-v8a/.phone-bridge.XXXXXX")
trap 'rm -f "$temp"' EXIT
"$tools/llvm-strip" --strip-unneeded -o "$temp" "$CARGO_TARGET_DIR/aarch64-linux-android/release/libphone_bridge.so"
check_alignment "$temp"
chmod 644 "$temp"
mv "$temp" "$out/arm64-v8a/libphone_bridge.so"

temp=$(mktemp "$out/arm64-v8a/.rc-files.XXXXXX")
"$tools/llvm-strip" --strip-unneeded -o "$temp" "$CARGO_TARGET_DIR/aarch64-linux-android/release/phone-files"
check_alignment "$temp"
chmod 644 "$temp"
mv "$temp" "$out/arm64-v8a/librc_files.so"

temp=$(mktemp "$out/arm64-v8a/.rc-run.XXXXXX")
"$tools/llvm-strip" --strip-unneeded -o "$temp" "$CARGO_TARGET_DIR/aarch64-linux-android/release/phone-run"
check_alignment "$temp"
chmod 644 "$temp"
mv "$temp" "$out/arm64-v8a/librc_run.so"

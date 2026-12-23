#!/bin/sh
set -eu
umask 077

if [ "$#" -lt 1 ] || [ "$#" -gt 2 ]; then
    printf '%s\n' 'Usage: sh tunnel/build-android-runtime.sh NEW_OUTPUT_DIRECTORY [UPSTREAM_SOURCE_ARCHIVE]' >&2
    exit 2
fi

: "${ANDROID_NDK_HOME:?Set ANDROID_NDK_HOME to the installed Android NDK.}"
ndk=$(cd "$ANDROID_NDK_HOME" && pwd -P)
cc="$ndk/toolchains/llvm/prebuilt/linux-x86_64/bin/aarch64-linux-android28-clang"
test -x "$cc"

version=0.0.21
source_sha=6dc0a82093a4d8d0f40ff3fcc3f0e7e20fc40d1492780f80089a2ccb95d0df18
source_name="tunnel-client-runtime-source-v$version"
mkdir -- "$1"
output=$(cd "$1" && pwd -P)
work=$(mktemp -d "$output/.build.XXXXXXXX")
trap 'rm -rf -- "$work"' EXIT
if [ "$#" -eq 2 ]; then
    cp -- "$2" "$work/source.tar.gz"
else
    curl --fail --location --silent --show-error --output "$work/source.tar.gz" \
        "https://github.com/openai/tunnel-client/releases/download/v$version/$source_name.tar.gz"
fi
printf '%s  %s\n' "$source_sha" "$work/source.tar.gz" | sha256sum -c
tar -xzf "$work/source.tar.gz" -C "$work" --no-same-owner --no-same-permissions
mkdir "$work/tmp"
cd "$work/$source_name"
GOTMPDIR="$work/tmp" GOOS=android GOARCH=arm64 CGO_ENABLED=1 GOTOOLCHAIN=local GOEXPERIMENT=nodwarf5 CC="$cc" \
    go build -mod=readonly -trimpath -buildvcs=false \
        -ldflags '-s -w -linkmode=external -X github.com/openai/tunnel-client/pkg/version.Flavor=runtime' \
        -o "$work/tunnel-client-runtime" ./cmd/client-runtime
cp LICENSE NOTICE "$output/"
mv "$work/tunnel-client-runtime" "$output/"
cd "$output"
sha256sum tunnel-client-runtime > SHA256SUMS.txt

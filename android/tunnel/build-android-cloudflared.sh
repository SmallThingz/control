#!/bin/sh
set -eu
umask 077

if [ "$#" -ne 1 ]; then
    printf '%s\n' 'Usage: sh tunnel/build-android-cloudflared.sh NEW_OUTPUT_DIRECTORY' >&2
    exit 2
fi

: "${ANDROID_NDK_HOME:?Set ANDROID_NDK_HOME to the installed Android NDK.}"
ndk=$(cd "$ANDROID_NDK_HOME" && pwd -P)
cc="$ndk/toolchains/llvm/prebuilt/linux-x86_64/bin/aarch64-linux-android28-clang"
test -x "$cc"

version=2026.10.7
source_sha=d268031cb8906675b6b6353f18a007e6fc028f170094c5ac9220493bc8147016
mkdir -- "$1"
out=$(cd "$1" && pwd -P)
work=$(mktemp -d "$out/.build.XXXXXXXX")
trap 'rm -rf -- "$work"' EXIT
curl --fail --location --silent --show-error --output "$work/cloudflared.tar.gz" \
    "https://github.com/cloudflare/cloudflared/archive/refs/tags/$version.tar.gz"
printf '%s  %s\n' "$source_sha" "$work/cloudflared.tar.gz" | sha256sum -c
tar -xzf "$work/cloudflared.tar.gz" -C "$work" --no-same-owner --no-same-permissions
mkdir "$work/tmp"
cd "$work/cloudflared-$version"

GOTMPDIR="$work/tmp" GOOS=android GOARCH=arm64 CGO_ENABLED=1 GOTOOLCHAIN=local GOEXPERIMENT=nodwarf5 CC="$cc"
export GOTMPDIR GOOS GOARCH CGO_ENABLED GOTOOLCHAIN GOEXPERIMENT CC

go build -mod=readonly -trimpath -buildvcs=false \
    -ldflags "-s -w -linkmode=external -extldflags=-Wl,-z,max-page-size=16384 -X main.Version=$version" \
    -o "$work/cloudflared" ./cmd/cloudflared

# Include attribution text for Go and the third-party modules compiled into cloudflared.
go list -mod=readonly -deps -f '{{with .Module}}{{if not .Main}}{{with .Replace}}{{.Path}} {{.Version}} {{.Dir}}{{else}}{{.Path}} {{.Version}} {{.Dir}}{{end}}{{end}}{{end}}' \
    ./cmd/cloudflared > "$work/modules.unsorted"
LC_ALL=C sort -u "$work/modules.unsorted" > "$work/modules"
go_license="$(go env GOROOT)/LICENSE"
if [ ! -f "$go_license" ]; then
    go_license=/usr/share/licenses/go/LICENSE
fi
{
    printf '%s\n\n' 'Go standard library'
    cat "$go_license"
    while IFS=' ' read -r path version dir; do
        [ -n "$path" ] || continue
        find "$dir" -type f \( -iname 'license*' -o -iname 'notice*' -o -iname 'copying*' -o -iname 'copyright*' \) \
            > "$work/notices.unsorted"
        LC_ALL=C sort "$work/notices.unsorted" > "$work/notices"
        while IFS= read -r notice; do
            printf '\n\n%s %s — %s\n\n' "$path" "$version" "${notice#"$dir/"}"
            cat "$notice"
        done < "$work/notices"
    done < "$work/modules"
} > "$work/THIRD_PARTY_NOTICES.txt"

cp LICENSE "$out/"
mv "$work/cloudflared" "$work/THIRD_PARTY_NOTICES.txt" "$out/"
cd "$out"
sha256sum cloudflared > SHA256SUMS.txt

#!/bin/sh
set -eu

out=$1
assets=$2
ndk=$3
openai=$4
cloudflare=$5
here=$(CDPATH= cd -- "$(dirname -- "$0")" && pwd)
mkdir -p "$out/arm64-v8a" "$assets"
rm -f -- "$out/arm64-v8a/librc_openai_tunnel.so" "$out/arm64-v8a/librc_cloudflared.so"
rm -f -- "$assets/openai-tunnel-LICENSE.txt" "$assets/openai-tunnel-NOTICE.txt" \
    "$assets/cloudflared-LICENSE.txt" "$assets/cloudflared-THIRD-PARTY-NOTICES.txt"
cc="$ndk/toolchains/llvm/prebuilt/linux-x86_64/bin/aarch64-linux-android28-clang"
"$cc" -Wall -Wextra -Werror -Os -s -Wl,-z,max-page-size=16384 "$here/launch-on-android.c" -llog -o "$out/arm64-v8a/librc_tunnel_launcher.so"
if [ -n "$openai" ]; then
    printf '%s  %s\n' 5f1d01a0ee50afd17608bef2a844f4bd6ff3eecf727c38994523a7c21e1cc9d1 "$openai/tunnel-client-runtime" | sha256sum -c
    install -m 755 "$openai/tunnel-client-runtime" "$out/arm64-v8a/librc_openai_tunnel.so"
    cp -- "$openai/LICENSE" "$assets/openai-tunnel-LICENSE.txt"
    cp -- "$openai/NOTICE" "$assets/openai-tunnel-NOTICE.txt"
fi
if [ -n "$cloudflare" ]; then
    printf '%s  %s\n' be226f356c308a3e66511650185cdc4008e92a81227d7c787a31cec062f29a02 "$cloudflare/cloudflared" | sha256sum -c
    install -m 755 "$cloudflare/cloudflared" "$out/arm64-v8a/librc_cloudflared.so"
    cp -- "$cloudflare/LICENSE" "$assets/cloudflared-LICENSE.txt"
    cp -- "$cloudflare/THIRD_PARTY_NOTICES.txt" "$assets/cloudflared-THIRD-PARTY-NOTICES.txt"
fi

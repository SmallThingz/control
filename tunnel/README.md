# control tunnel clients

control launches one selected connector on Android. The MCP listener binds phone loopback and requires a bearer. The Android launcher binds the connector's lifetime to the app process.

## ChatGPT

The release client is OpenAI's runtime-only `tunnel-client-runtime` v0.0.21. Both pinned Android clients use Go 1.27.4 with explicit `GOEXPERIMENT=nodwarf5`, NDK 29.0.14206865, ARM64, cgo, and the native resolver. The experiment is part of binary identity even for stripped executables; relying on the build host's ambient setting changes the pinned hashes. `build-android-runtime.sh` downloads and verifies the pinned upstream source archive. Pass a bundle matching the packaging pin through `rcOpenAiRuntimeBundle`.

Matching those toolchain versions alone does not guarantee the same complete ELF
hash. Go build-ID inputs also depend on the compiler command/path. The cloud
rebuild on 2026-11-24 matched the installed pinned OpenAI client's executable
content but differed in its Go and GNU build-ID notes. Qualification reconstructed
the existing public artifact by transferring those two notes from the installed
APK, after verifying the original full binary hash and equality of every other
byte, then checked the reconstructed full binary against the unchanged packaging
pin. This is recovery of an existing pinned artifact, not a claim that the fresh
source build is byte-for-byte reproducible on arbitrary hosts. Preserve the build
environment or distribute the verified bundle; do not weaken the hash gate.

Use an existing private OpenAI tunnel attached to the intended ChatGPT workspace and a dedicated runtime key authorized to use it. Under **Settings → Tunnel**, select ChatGPT and save the tunnel ID, runtime key and optional organization ID. Use the separate MCP bearer from **Settings → Controller** to authenticate calls through the tunnel. control reports connected after the client records a successful control-plane poll. [OpenAI tunnel guide](https://developers.openai.com/api/docs/guides/secure-mcp-tunnels)

## Cloudflare

`build-android-cloudflared.sh` uses the pinned Cloudflare source and produces an ARM64 Android executable with its license and third-party notices. Package it with `rcCloudflareRuntimeBundle`. In the Cloudflare dashboard, route the desired private hostname to `http://127.0.0.1:8766`. Select Cloudflare in control and save the tunnel connector token. Use `Authorization: Bearer <MCP bearer>` when calling `/mcp` through that hostname. Keep the hostname access-controlled. [Cloudflare run parameters](https://developers.cloudflare.com/tunnel/reference/run-parameters/)

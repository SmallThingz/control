# control tunnel clients

control launches one selected connector on Android. The MCP listener binds phone loopback and requires a bearer. The Android launcher binds the connector's lifetime to the app process.

## ChatGPT

The release client is OpenAI's runtime-only `tunnel-client-runtime` v0.0.21. The Android build uses Go 1.27.4, NDK 29.0.14206865, ARM64, cgo, and the native resolver. `build-android-runtime.sh` downloads and verifies the pinned upstream source archive. Pass its output directory through `rcOpenAiRuntimeBundle`.

Use an existing private OpenAI tunnel attached to the intended ChatGPT workspace and a dedicated runtime key authorized to use it. Under **Settings → Tunnel**, select ChatGPT and save the tunnel ID, runtime key and optional organization ID. Use the separate MCP bearer from **Settings → Controller** to authenticate calls through the tunnel. control reports connected after the client records a successful control-plane poll. [OpenAI tunnel guide](https://developers.openai.com/api/docs/guides/secure-mcp-tunnels)

## Cloudflare

`build-android-cloudflared.sh` uses the pinned Cloudflare source and produces an ARM64 Android executable with its license and third-party notices. Package it with `rcCloudflareRuntimeBundle`. In the Cloudflare dashboard, route the desired private hostname to `http://127.0.0.1:8766`. Select Cloudflare in control and save the tunnel connector token. Use `Authorization: Bearer <MCP bearer>` when calling `/mcp` through that hostname. Keep the hostname access-controlled. [Cloudflare run parameters](https://developers.cloudflare.com/tunnel/reference/run-parameters/)

# Control

Control runs an attended Android control session and its own outbound tunnel on the phone. Turn on the targets you want and tap **Start**. **Tunnel connected** means the connector has reached its provider. Individual remote actions still need approval on the phone.

- **ChatGPT** uses the OpenAI tunnel client. The private APK includes the dedicated tunnel configuration and the local MCP bearer.
- **Cloudflare** uses `cloudflared`. In Cloudflare, point the configured hostname to `http://127.0.0.1:8766`. Enter its connector token under **Settings → Tunnel**. The caller also needs the MCP bearer. [Cloudflare configuration](https://developers.cloudflare.com/tunnel/configuration/)
- **Root** uses authorized root-mode Shizuku. Control checks the service's effective UID before admitting root for a session. The selection is remembered.
- **Keep listener available in background** also requests listener startup during Direct Boot. The phone can reconnect the tunnel before the first unlock. Approval and browser use require unlocking and opening Control.
- **Exports** opens Android's save dialog after confirmation. The browser archive can contain cookies and signed-in sessions. The app archive can contain tunnel credentials and settings. Handle both as secrets.

## Build

Linux, Android SDK Platform 37, Build Tools 37.0.0, NDK 29.0.14206865, Rust with `aarch64-linux-android`, and Go 1.27.4 build the Android client binaries. Gradle fetches and verifies the pinned Kotlin UI source dependency automatically. [Kotlin UI pin](third_party/native-ui/source.json)

```sh
sh tunnel/build-android-runtime.sh build/control-openai-client
sh tunnel/build-android-cloudflared.sh build/control-cloudflare-client
./gradlew :app:testDebugUnitTest :app:lintRelease :app:assembleRelease \
  -PrcOpenAiRuntimeBundle="$PWD/build/control-openai-client" \
  -PrcCloudflareRuntimeBundle="$PWD/build/control-cloudflare-client"
```

The connector bundles are optional for a source build. The APK runs only the selected connector. For a private build, supply `-PrcReleaseBootstrapFile` and `-PrcChatGptTunnelFile` as paths to owner-only input files, plus `--no-build-cache --no-configuration-cache`. The tunnel file has the tunnel ID, dedicated runtime key, and optional organization ID on separate lines. Do not commit those files. Use `scripts/sign-preview.py --output-dir` with an owner-only build directory and the intended signer. Anyone who can extract a private APK can read its bundled credentials.

```sh
cargo test --locked --release --manifest-path native/bridge/Cargo.toml
```

[Protocol](native/bridge/PROTOCOL.md) · [Connector build instructions](tunnel/README.md)

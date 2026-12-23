# Control

- [Android](android/README.md) contains the Kotlin app, Android runtime and MCP provider SDK. Run `./gradlew :app:assembleDebug :app:testDebugUnitTest` in `android`.
- [Core](core) holds shared Rust code and browser API definitions.
- [Desktop](desktop) contains the Linux service. Run `cargo build --locked --release --manifest-path desktop/Cargo.toml` with Go on PATH for the embedded tunnel.
- [Extension](extension) contains the browser client. Run `bun install --frozen-lockfile --ignore-scripts` and `bun run build` here with rsvg-convert and Python installed. Load `dist/extension` and pair it with the CLI using the local key in `~/.config/remote-control/extension/pairing-key`.

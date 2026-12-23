# Control

- [Android](android/README.md) contains the Kotlin app, Android runtime and MCP provider SDK. Run `./gradlew :app:assembleDebug :app:testDebugUnitTest` in `android`.
- [Core](core) holds shared Rust code and browser API definitions.
- [Desktop](desktop) contains the Linux service. Run `cargo build --locked --release --manifest-path desktop/Cargo.toml` with Go on PATH for the embedded tunnel.
- [Extension](extension) contains the browser client. Run `bun install --frozen-lockfile --ignore-scripts` and `bun run build` here with rsvg-convert and Python installed. Load `dist/extension` and pair it with the CLI using the local key in `~/.config/remote-control/extension/pairing-key`.

## Linux dashboard

Build with Qt 6 Widgets using `mkdir -p .tmp/qt && cd .tmp/qt && qmake6 ../../desktop/ui/control.pro && make`. Launch `control` independently. The CLI never starts the dashboard. The login switch registers the selected `remote-control` executable in XDG autostart. Configure the service first with `remote-control quickstart`.

The dashboard keeps the latest 200 redacted command previews in a private `~/.config/remote-control/commands.json`. Avoid putting credentials on command lines. Integrations accepts Streamable HTTP endpoints over HTTPS or loopback HTTP. The running host exposes MCPs through `mcp_get` and `mcp` on both PC selections. Uninstall removes dashboard entries. For servers defined in the service configuration, it disables the entry without rewriting that configuration. Already dispatched requests can finish.

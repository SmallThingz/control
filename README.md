# Control

- [Android](android/README.md) contains the Kotlin app, Android runtime and MCP provider SDK. Run `./gradlew :app:assembleDebug :app:testDebugUnitTest` in `android`. Run plugin tests with JDK 21 and SQLite 3.50.4 on PATH. Point `CONTROL_PLUGIN_SOURCE` at the injector-plugins checkout. The reviewed archive tests also use `MIUI_REVIEWED_ZIP`, `MIUI_BUDGET_ZIP` and `MIUI_CODE_ONLY_ZIP`. Tests requiring absent external artifacts report skips.
- [Core](core) holds shared Rust code and browser API definitions.
- [Desktop](desktop) contains the Linux service. Run `cargo build --locked --release --manifest-path desktop/Cargo.toml` with the Cap’n Proto compiler, SQLite development files and Go available at build time. The OpenAI transport is linked at build time. Rust handles named Cloudflare HTTP/2 tunnels and SQLite topics in process.
- [Extension](extension) contains the browser client. Run `bun install --frozen-lockfile --ignore-scripts` and `bun run build` here with rsvg-convert and Python installed. Load `dist/extension` and pair it with the CLI using the local key in `~/.config/control/extension/pairing-key`. Run `bun run test` for userscript lifecycle and storage checks. Use `bun run build:speech` to include Kokoro.

## Linux dashboard

On Arch Linux, run `makepkg -si` in `desktop/` to install `smallthingz.control`. Launch the dashboard with `control ui`. Use `control quickstart` to configure an OpenAI connection, or supply a named Cloudflare configuration in `~/.config/control/control.config.json`. The service reads the existing tunnel credentials directly. Run `systemctl --user enable --now control` to start the service at login. The dashboard login switch controls the same user service.

The dashboard keeps the latest 200 redacted command previews in a private `~/.config/control/commands.json`. Avoid putting credentials on command lines. Integrations accepts Streamable HTTP endpoints over HTTPS or loopback HTTP. The running host exposes MCPs through `mcp_get` and `mcp` on both PC selections. Uninstall removes dashboard entries. For servers defined in the service configuration, it disables the entry without rewriting that configuration. Already dispatched requests can finish.

# Control

- [Android](android/README.md) contains the Kotlin app, Android runtime and MCP provider SDK. Run `./gradlew -PmysyncClientAar=/path/to/shared-mysync-client.aar -PmysyncClientAarSha256="$EXPECTED_MYSYNC_AAR_SHA256" :app:assembleDebug :app:testDebugUnitTest` in `android`. The common MySync AAR is Java-only; the actual provider is separately installed. Run plugin tests with JDK 21 and SQLite 3.50.4 on PATH. Point `CONTROL_PLUGIN_SOURCE` at the injector-plugins checkout. The reviewed archive tests also use `MIUI_REVIEWED_ZIP`, `MIUI_BUDGET_ZIP` and `MIUI_CODE_ONLY_ZIP`. Tests requiring absent external artifacts report skips.
- [Core](core) holds shared Rust code and browser API definitions.
- [Desktop](desktop) contains the Linux service. Run `cargo build --locked --release --manifest-path desktop/Cargo.toml` with the Cap’n Proto compiler, SQLite development files and Go available at build time. The OpenAI transport is linked at build time. Rust handles named Cloudflare HTTP/2 tunnels and SQLite topics in process.
- [Extension](extension) contains the browser client. Run `bun install --frozen-lockfile --ignore-scripts` and `bun run build` here with make and rsvg-convert installed. Load `dist/extension` and pair it with the CLI using the local key in `~/.config/control/extension/pairing-key`. Run `bun run test` for userscript lifecycle and storage checks. Use `bun run build:speech` to include Kokoro (requires a native C++17 compiler and the system PCRE2 development library and gzip; the build-only helper is not included in the extension).
  To verify the pinned native speech transformer without running a model, create an owned temporary directory with `build_dir=$(mktemp -d)`, compile `c++ -std=c++17 -O2 extension/build-tools/build-kokoro.cpp -lpcre2-8 -o "$build_dir/build-kokoro"`, run the executable with `node_modules/kokoro-js/dist/kokoro.web.js` and a private generated output path, and check the output SHA-256 `15377e38efc039fde8c676caab5b60adaaece1c75525e2b6e1a6b92dca3458c9`. Compile the same source with `-DCONTROL_KOKORO_TEST` to run the native exact-output, pattern, Unicode and malformed-UTF-8 tests against the input and generated output.

### Private linked-device file send
On Linux with Centeral desktop 0.1.0-8 or newer, Control's `rd/exchange` can send an exact regular file to a selected same-account device without an attachment bridge. Discover the target with `linked_device_roster`, review it with `linked_device_review`, then call `rd_to_linked_device` on the same selected PC using the returned original ID, approved path, exact byte count and SHA-256. The receiver must accept and save it. Use `linked_transfer_status` or `linked_transfer_cancel` with the original ID; never automatically retry an uncertain transfer. Linked-device receive is not provided by this operation.

### Private scripts and settings sync
Use **MySync** in the Control manager on desktop first, then enable it on the linked Android device. Control uses the installed MySync service directly; no separate sync permission dialog or legacy repository transport is needed. The desktop creates the first verified seed; Android keeps its local scripts and old repository cache until it arrives. Existing GitHub auto-sync is paused, not used as a fallback. Received definitions are saved but require local activation; conflicting definitions/settings can be reviewed without losing either version. Browser/site credentials, private script storage and device-local overrides do not sync.

For the owned portable-model and actual registry fixture:
```sh
cargo build --manifest-path core/Cargo.toml --features scripts --example portable-sync-plan
CONTROL_PORTABLE_PLAN_BIN="$PWD/core/target/debug/examples/portable-sync-plan" bun run test:centeral
```

## Linux dashboard

On Arch Linux, run `makepkg -si` in `desktop/` to install `smallthingz.control`. Launch the dashboard with `control ui`. Use `control quickstart` to configure an OpenAI connection, or supply a named Cloudflare configuration in `~/.config/control/control.config.json`. The service reads the existing tunnel credentials directly. Run `systemctl --user enable --now control` to start the service at login. The dashboard login switch controls the same user service.

The Qt dashboard uses the shared SmallThingz desktop UI policy and widgets, including live system palette changes, sharp menus, side surfaces and slim scrollbars. Arch packaging verifies and extracts its pinned UI archive. For a direct Qt-only build, extract that exact archive and run `qmake6 /absolute/path/to/control/desktop/ui/control.pro "SMALLTHINGZ_UI=/absolute/path/to/ui-0be9246371e841ccd31e7c30f21aa2ca97405adf"` from a separate build directory; an absent library is an error, not a fallback to a duplicated local theme. The package check runs a focused offscreen theme/scrollbar/menu smoke at 1× and 2× without constructing a real dashboard or touching its service or account state.

The dashboard keeps the latest 200 redacted command previews in a private `~/.config/control/commands.json`. Avoid putting credentials on command lines. Integrations accepts Streamable HTTP endpoints over HTTPS or loopback HTTP. The running host exposes MCPs through `mcp_get` and `mcp` on both PC selections. Uninstall removes dashboard entries. For servers defined in the service configuration, it disables the entry without rewriting that configuration. Already dispatched requests can finish.

### Userscript browser policies

Enabled Control packages can include a file named `browser-policy.json`. The extension worker applies its rules before requests reach a page, including the first navigation after the rules have been installed. Review this file before enabling a package. An all-websites package can affect the whole browser profile, including tabs that were already open.

```json
{
  "version": 1,
  "default": {
    "requestHeaders": {
      "User-Agent": "ExampleBrowser/1.0",
      "Accept-Language": "en-AU,en;q=0.9",
      "Referer": null
    },
    "deny": ["camera", "geolocation"],
    "blockWorkers": true,
    "blockResources": ["ping"]
  }
}
```

- Use an exact origin, a list of exact origins, or `all-websites`. Rules match the request destination. A site's third-party resources can have different policies. An HTTP(S) scope includes the corresponding WS(S) endpoint. Host globs are unsupported.
- Set request headers to printable strings or use `null` to remove them. Supported names include User-Agent, Accept, Accept-Language, Referer, cache preferences, client hints and custom X- headers. Credentials, cookies and routing headers are excluded. A header rule alone does not modify JavaScript's `navigator` properties.
- `deny` appends Permissions-Policy restrictions to documents. `blockWorkers` appends a worker-src restriction. `blockResources` accepts Chrome resource types such as image, media, font and ping. These settings can break sites.
- All-websites packages can use `default.blockContent`, for example `["camera","microphone","location","notifications"]`, and top-level `privacy`, for example `{"networkPredictionEnabled":false,"webRTCIPHandlingPolicy":"disable_non_proxied_udp"}`. Privacy preferences are profile-wide. For native site exceptions, Control releases wildcard content blocks and retains document restrictions and explicit per-host blocks. Chrome can apply domain exclusions to subdomains.
- With `settings: true`, Control reads `enabled`, `browserPrivacy`, `features` and hostname overrides in `sites` from `ui/settings.json`. Each top-level `features` entry in the policy is another rule group, enabled by the matching settings boolean. With `customUserAgent: true`, a nonempty `userAgent` setting supplies the request header. The package controls which settings it makes editable.
- Save settings or enable, disable or remove the script to reconcile browser rules. Reload existing documents to apply document policies and page guards. Inspect `(await control.call("bridge_status", {})).result.browser_policy` for applied rule counts and browser support warnings. The page receives neither the Chrome API nor network traffic.

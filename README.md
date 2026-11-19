# RC (Remote Control)

RC is a standalone Android app (`app.smallthingz.rc`) that lets an MCP client request actions on a paired phone. Start the bridge in the app, then connect the client to the authenticated MCP listener. Each on-device session creates a fresh device pairing token. You can opt in to keep the controller's MCP bearer for later starts. Keep both credentials private.

Keep RC in the foreground for regular sessions. Review the requested action, then tap **Allow once** or **Deny**. Leaving RC revokes a regular session. The separate **Control another app** preview keeps one selected app in scope and uses a visible Stop notification. Each action still requires review on the phone. [App-control setup](native/bridge/PROTOCOL.md#control-another-app)

Download the signed 0.1.0 preview (version code 18) for ARM64 Android 9 or later. Verify the downloaded APK against the SHA-256 checksum. The preview certificate SHA-256 is `7ec1120aabe42899d857c04fe90e24d4586cf3c4201b8a05b5dbcfb4ce49ffea`. [ARM64 APK](dist/rc-arm64-v8a.apk) · [Checksum](dist/rc-arm64-v8a.apk.sha256)


## Preview verification

Version 18 retained the app data during an ARM64 Android update. The checked Block ads switch reached 4.91:1 contrast against its track in dark mode, up from 1.78:1 in version 17. At 2× text size the switch and browser label moved together to their own row. The entry controls stacked with both labels visible. The original text size was restored. The build passed 43 JVM tests and the signed package audit, with zero lint errors and 36 warnings. Clipboard behavior was outside this verification.

A local MCP client received the full result of an individually approved Android shell command on version 17. On version 18 the ChatGPT plugin received a connected status through the desktop tunnel and USB forward and queued a fixed Android identity check. The phone showed completion after one approval. The plugin's receipt lookup returned `Unknown request`, so delivery of that result remains unverified. The earlier tool catalog refresh also remains unconfirmed.

The tested profile could not find Termux and reported Shizuku disabled. The phone-only tunnel and cross-app control still need device qualification.

| Method | What the client can request |
| --- | --- |
| Android shell | Run an individually approved command as RC's app UID, or verify that UID and its app-files directory. |
| Shizuku | With RC authorized in Shizuku, run individually approved commands in Android shell mode, or check the service identity. |
| Termux | With `RUN_COMMAND` and external apps allowed, run an individually approved command, check the Termux home directory, or request a manual handoff. |
| RC browser | Open HTTPS pages, navigate and scroll in RC's WebView. The client can request reviewed link lists and follow link references. Optional CDP actions target this same WebView through Shizuku. |

When Android recreates the disconnected browser for a configuration change, RC keeps its address draft and WebView history in memory when they fit. The WebView may fetch the restored page again.

Each command approval shows its backend, UID, executable, complete arguments, and working directory. RC observes short commands for up to 30 seconds and retains up to 2,048 UTF-8 bytes of output. An unknown outcome means RC lost observation. The command or its children may still be running.

## Source and build

On Linux, install Git, Python 3.9+, a JDK compatible with the Gradle wrapper, Android SDK Platform 37, Build Tools 37.0.0, NDK 29.0.14206865 and Rust with the `aarch64-linux-android` target. Set `ANDROID_HOME` to the SDK. The bootstrap script fetches the public Kotlin UI base and applies the bundled Git commits to check out Reverb's pinned `native-ui` revision `4c71d3e6a249f286595e54622c1f0b31f0bbbaf5` in the ignored build directory. [Library pin](third_party/native-ui/source.json)

```sh
python3 scripts/prepare-native-ui.py
./gradlew :app:testDebugUnitTest :app:lintRelease :app:assembleRelease
python3 scripts/sign-preview.py
```

The signing script uses a private, machine-local preview key. A new signer produces a different certificate. Android requires the same certificate for updates to an existing installation.

The Android app lives in `app`. Its native bridge builds directly from the Rust source and lockfile in `native/bridge`. Run the host transport tests from the repository root with Python 3 installed. The command uses the app's existing Cargo target directory. Add `--offline` after fetching the locked dependencies once.

```sh
CARGO_TARGET_DIR="$PWD/app/build/native/phone-bridge" \
  cargo test --locked --release --manifest-path native/bridge/Cargo.toml
```

To regenerate the Android dependency notices, run `python3 native/bridge/generate-notices.py` with the locked dependency graph cached locally.

The Android phone UI and bridge originated in Core. The bridge adapts the MIT-licensed Streamable HTTP listener pattern from codex-free. The source license and bundled dependency notices are included. [Upstream license](native/bridge/LICENSE.codex-free) · [Android notices](app/src/main/assets/licenses/phone-bridge/NOTICE.txt)

## Connecting a client

From the root of a local RC checkout, register the marketplace and install its plugin in Codex:

```sh
codex plugin marketplace add "$PWD"
codex plugin add rc@rc
```

To connect without ADB, use Termux on the phone or pair RC with an existing private HTTPS bridge. For a ChatGPT connection through OpenAI's runtime, the tunnel operator supplies a dedicated API key separately. [No-ADB setup](tunnel/README.md#on-the-phone-with-termux)

The `rc` plugin under `plugins/rc` uses `RC_MCP_TOKEN` and connects to port 8766 on the client's loopback interface. For a desktop client, establish the documented USB forward or configure the private tunnel. The protocol guide describes actions, connection lifetime and request receipts. [Bridge protocol](native/bridge/PROTOCOL.md) · [Tunnel setup](tunnel/README.md)

### Using another host port in Codex

If 8766 is occupied, first establish your own RC listener or device-specific USB forward on a different host port. Use the actual port that RC bound or ADB allocated. An existing listener alone does not establish ownership. [Bridge and USB port setup](tunnel/README.md#linux-host-with-a-usb-connected-android-phone)

For example, if you verified that RC owns host port 18766, these options select it for one Codex invocation. Set **both** fields because overriding the URL replaces the plugin's server definition, including its bearer-token setting. Check the effective configuration before supplying your session token:

```sh
codex -c 'mcp_servers.rc.url="http://127.0.0.1:18766/mcp"' \
      -c 'mcp_servers.rc.bearer_token_env_var="RC_MCP_TOKEN"' mcp list --json
```

Confirm the single `rc` entry shows the verified URL and `RC_MCP_TOKEN`. Supply the token privately in the environment, then launch Codex with the same two `-c` options and omit `mcp list --json`. Each new invocation needs the options when using that port.

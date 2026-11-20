# RC (Remote Control)

RC is a standalone Android app (`app.smallthingz.rc`) that lets an MCP client request actions on a paired phone. Start the bridge in the app, then connect the client to the authenticated MCP listener. Each on-device session creates a fresh device pairing token. You can opt in to keep the controller's MCP bearer for later starts. Keep both credentials private.

Keep RC in the foreground for regular sessions. Review the requested action, then tap **Allow once** or **Deny**. Leaving RC revokes a regular session. The separate **Control another app** preview keeps one selected app in scope and uses a visible Stop notification. Each action still requires review on the phone. [App-control setup](native/bridge/PROTOCOL.md#control-another-app)

To keep the on-device plugin listener available, remember the local controller, then enable **Keep RC available in background**. Android can restart this service after a process kill, a reboot after first unlock, or an RC update. The notification can turn background mode off. Open RC and start a fresh session to approve actions. Android force-stop requires opening the app again. A remote client still needs its configured private route to the listener. [Connection setup](tunnel/README.md)

Download the signed RC32 preview for ARM64 Android 9 or later. The release includes the APK and its SHA-256 checksum. The signing certificate SHA-256 is `7ec1120aabe42899d857c04fe90e24d4586cf3c4201b8a05b5dbcfb4ce49ffea`. [GitHub release](https://github.com/ItsMeSamey/rc/releases/tag/v0.1.0-rc.32)

The private RC32 APK includes its controller bearer. On first launch, RC can import it into app-private data encrypted with Android Keystore. Existing controllers take precedence. Source builds use the normal controller setup. Install later releases as updates to retain that setup. Uninstalling RC removes the saved controller from that phone.


## Preview verification

Version 31 updated version 30 with the same signer, app UID and data directory. With background mode enabled, the installed plugin reached the listener after package replacement while AllDoc stayed in the foreground. No credential was entered during the update.

Version 27 updated version 26 on an ARM64 phone with the same signer, app UID and data directory. An attended Termux command showed its executable, arguments, working directory and UID before approval. It returned exit code 7 and all 79 expected bytes, including Termux's trailing newline. The session was stopped, its USB forward removed and the previous app restored. All 49 JVM tests passed. Lint reported zero errors and 36 warnings.

Version 26 was installed as an ARM64 Android update over version 25 and retained its app data. With Termux 0.118.3, the test preserved the bundled settings and added `allow-external-apps=true`. RC displayed the granted Android permission. A local MCP session chose Termux by default with Android also allowed. After one approval on the phone, `workspace_status` reported `/data/data/com.termux/files/home`. The same session advertised `shell_exec` in its tool list. Execution coverage in this session was limited to the fixed workspace check. The test stopped the session, removed its temporary USB forward, and restored the previous foreground app. Version 26 passed the signed package audit. Lint reported zero errors and 36 warnings.

A separate attended Termux command on version 26 returned exit code 7 and the expected working directory, literal argument, and diagnostic text. The exact-byte assertion failed because the combined output included an additional blank line and a final newline.

The version 25 standalone browser kept the current page visible after an invalid address was submitted. Back cleared the address warning, and Forward restored the fragment without bringing the warning back.

Version 24 was installed as an ARM64 Android update over version 22 and retained its app data. In the standalone browser, Tab moved focus away from the address and kept the draft and keyboard visible. Reload restored the current HTTPS address and dismissed the keyboard. In disconnected setup, the Android target stayed unchecked after recreating the activity at 2× text size, and **Start session** stayed disabled. The check restored the original font and target selection. Version 24 passed all 48 JVM tests and the signed package audit, with zero lint errors and 36 warnings.

Version 21 was installed as an ARM64 Android update and retained its app data. At 2× text size, the paired browser kept the HTTPS origin visible after navigation. Opening and closing session controls preserved the public page, address selection, and keyboard. Restoring the original font recreated the activity, ended the session, and displayed a prompt to start a new one. Version 21 passed all 43 JVM tests and the signed package audit, with zero lint errors and 36 warnings.

On version 19, one authenticated local MCP session opted in when requesting the fixed Android identity check. After one approval on the phone, a distinct authenticated MCP session received the completed result with its private receipt proof. The result reported RC’s app UID and verified the app-files working directory. A separate attended browser request opened `https://example.com/` and rendered the page on the phone.

On version 18, the ChatGPT plugin connected through the desktop tunnel and USB forward and queued a fixed identity check. The phone showed completion. The plugin receipt lookup returned `Unknown request`. The version 19 receipt proof was tested locally. The latest ChatGPT tool catalog observed after refresh still lacked `shell_exec`. Stopping an on-phone session closes its MCP listener, so a cloud caller may receive an upstream error instead of a phone status.

Shizuku remained disabled in the tested profile. The phone-only tunnel, cross-app control, and clipboard behavior still need device qualification.

| Method | What the client can request |
| --- | --- |
| Android shell | Run an individually approved command as RC's app UID, or verify that UID and its app-files directory. |
| Shizuku | With RC authorized in Shizuku, check the service identity or approve one command at a time. In root mode, enable **Allow root command requests this session** before starting the session. |
| Termux | With `RUN_COMMAND` and external apps allowed, run an individually approved command, check the Termux home directory, or request a manual handoff. |
| RC browser | Open HTTPS pages, navigate and scroll in RC's WebView. The client can request reviewed link lists and follow link references. Optional CDP actions target this same WebView through Shizuku. |

When Android recreates the disconnected browser for a configuration change, RC keeps its address draft and WebView history in memory when they fit. The WebView may fetch the restored page again.

Each command approval shows its backend, UID, executable, complete arguments, and working directory. RC observes short commands for up to 30 seconds and retains up to 2,048 UTF-8 bytes of output. Termux receipts combine line-buffered stdout and stderr as text. An unknown outcome means RC lost observation. The command or its children may still be running.

### Set up the Termux target

1. If Termux is missing from the phone's main Android profile, install the suggested stable main app from [F-Droid](https://f-droid.org/packages/com.termux/). If it is already installed, keep its existing installation and signing source. Open Termux once and wait for its shell prompt. [Termux installation guide](https://github.com/termux/termux-app#installation)
2. In Termux, set `allow-external-apps=true` in `~/.termux/termux.properties`, keeping any other settings. In RC, select **Termux** and tap **Grant RC Termux access** to approve the Android permission. [Termux command setup](https://github.com/termux/termux-app/wiki/RUN_COMMAND-Intent)
3. With RC in the foreground, start a session and connect a fresh MCP client. When Termux is an allowed target, `status` selects it by default. To verify workspace access, request `workspace_status` and approve it on the phone. A completed receipt reports `/data/data/com.termux/files/home` as the working directory.

### Check root execution

On a rooted phone, start Shizuku in root mode and authorize RC in Shizuku. In RC, select **Shizuku** and enable **Allow root command requests this session**, then start a session. In `invoke`, use `target: "shizuku"` and request `shell_exec` with `/system/bin/id`, arguments `["-u"]`, and working directory `/`. The phone must show **UID 0** before approval. The completed receipt should report UID `0`, exit code `0`, and output `0` followed by a newline.

## Source and build

On Linux, install Git, Python 3.9+, a JDK compatible with the Gradle wrapper, Android SDK Platform 37, Build Tools 37.0.0, NDK 29.0.14206865 and Rust with the `aarch64-linux-android` target. Set `ANDROID_HOME` to the SDK. Gradle fetches Kotlin UI from its GitHub repository on the first online build. It applies the bundled Reverb commits, verifies the source pin and caches that revision under the Gradle user home. Later builds can use the verified cache offline. [Library pin](third_party/native-ui/source.json)

```sh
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

To connect without ADB, pair RC with an existing private HTTPS bridge. The phone-hosted Termux tunnel instructions also describe how to check the runtime's Android compatibility, which still needs physical verification. For a ChatGPT connection through OpenAI's runtime, the tunnel operator supplies a dedicated API key separately. [No-ADB setup](tunnel/README.md#on-the-phone-with-termux)

The `rc` plugin under `plugins/rc` uses `RC_MCP_TOKEN` and connects to port 8766 on the client's loopback interface. For a desktop client, establish the documented USB forward or configure the private tunnel. The protocol guide describes actions, connection lifetime and request receipts. [Bridge protocol](native/bridge/PROTOCOL.md) · [Tunnel setup](tunnel/README.md)

### Using another host port in Codex

If 8766 is occupied, first establish your own RC listener or device-specific USB forward on a different host port. Use the actual port that RC bound or ADB allocated. An existing listener alone does not establish ownership. [Bridge and USB port setup](tunnel/README.md#linux-host-with-a-usb-connected-android-phone)

For example, if you verified that RC owns host port 18766, these options select it for one Codex invocation. Set **both** fields because overriding the URL replaces the plugin's server definition, including its bearer-token setting. Check the effective configuration before supplying your session token:

```sh
codex -c 'mcp_servers.rc.url="http://127.0.0.1:18766/mcp"' \
      -c 'mcp_servers.rc.bearer_token_env_var="RC_MCP_TOKEN"' mcp list --json
```

Confirm the single `rc` entry shows the verified URL and `RC_MCP_TOKEN`. Supply the token privately in the environment, then launch Codex with the same two `-c` options and omit `mcp list --json`. Each new invocation needs the options when using that port.

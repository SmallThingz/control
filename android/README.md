# control

Build with the shared, Java-only MySync client AAR: `-PmysyncClientAar=/path/to/shared-mysync-client.aar -PmysyncClientAarSha256="$EXPECTED_MYSYNC_AAR_SHA256"` (or `MYSYNC_CLIENT_AAR` and `MYSYNC_CLIENT_AAR_SHA256`). Use the same release artifact as other Android consumers. No native MySync library is bundled; the separately installed service performs sync.

App developers: the [Android MCP provider SDK](android-mcp-provider/README.md) in this repository exposes your app's actions, settings and screens through registered tools, with built-in consent and revocation. A runnable example lives in `samples/mcp-provider`.

Control can host MCP directly on Android or connect through an outbound tunnel. Enable the targets you want and tap **Start** to authorize those targets for the session. **Stop** revokes the session.

- **Local** serves Streamable HTTP at `http://<phone-ip>:<port>/mcp`. Under **Settings → Provider**, select **Local**, enter the phone’s Wi-Fi IPv4 address and a port, apply the settings, and start the session. Connect with the **Client token** as a bearer. The default address, `127.0.0.1`, is reachable only from the phone. If Wi-Fi assigns the phone a new address, stop the session, apply the new bind address, and start again. For port forwarding, enter the client-facing origin if its hostname or port differs. Configure the router separately and use HTTPS at a reverse proxy for internet traffic. Device pairing always stays on loopback.
- **ChatGPT** uses the OpenAI tunnel client. Under **Settings → Provider**, select ChatGPT, enter your tunnel ID and dedicated runtime key, then apply the change. Undo discards pending edits.
- **Cloudflare** offers managed named connections and temporary Quick Tunnel links. Under **Settings → Provider → Cloudflare**, choose **Named tunnel** and sign in to create or select a compatible connection; Control fills in the connection details. **Temporary link** needs no Cloudflare account and is intended for testing. Apply the selected mode and settings before Start. [Cloudflare and plugin setup](docs/cloudflare-setup.md)
- **Root** uses `su` after the device’s root manager grants control access. control checks UID 0 before dispatch. **Shizuku** uses its own permission and the selected broker mode, root (UID 0) or shell (UID 2000).
- **Termux** requires its Run Command permission and external commands enabled in Termux. The toggle turns on after Termux returns a successful probe.
- **App control** uses Android’s accessibility grant and notifications. Start a session with Android enabled to use supported controls in the focused app. System permission screens and sensitive windows remain protected. Use the session notification to stop.
- **Background sessions** keep authorized MCP integrations and selected shell targets available after you leave Control. An authorized installed browser can also report its status, list tabs and handle supported navigation in the background. Interactive controls in Control’s built-in browser need a focused window. Background operation requires session notifications. An acknowledged session holds a CPU wake lock, and selected, granted Shizuku or Root access can renew a temporary Doze exemption. Stop revokes the run and releases its resources.
- **After an app update**, Control uses the saved run to reconnect the same controller and rechecks its target permissions. If Android delays the update broadcast, opening Control can finish recovery when Android confirms the update interrupted that run. A recovered Cloudflare Temporary link gets a new URL and requires fresh client authorization. A stopped run stays stopped.
- **Backups** use one ZIP for Control settings and credentials, browser data, local apps, skills, memory, and messages. In Settings, choose **Export**, review what the backup contains, and pick a destination. Choose **Import** to restore it. Control also recognizes earlier settings and browser backups. A browser profile may need a restart to finish restoring. Keep the ZIP private because it can contain access tokens and cookies.

For Cloudflare in ChatGPT, copy the **MCP server URL**, choose OAuth and leave the advanced client fields empty. Control supports automatic client identification (CIMD) and asks you to approve the connection on your phone. For explicit client configuration, copy the generated **OAuth client ID** and leave the secret empty. **Rotate all fallback credentials** stages new Control credentials together until you select **Apply**. Cloudflare supplies the connector token when you select a tunnel. [Cloudflare setup](docs/cloudflare-setup.md)

Use `mode` to check the connection, `cd` to select a phone working directory, and `context` to read project instructions. Use `exec` to run commands, `interact` to manage command output and input, and `read`, `write`, and `patch` for UTF-8 files. Use `mcp_get` to discover the `files`, `ui`, `requests`, and `apps` sources, then call their tools with `mcp`. Use `job` for request outcomes and cancellation. [Android MCP profile](docs/ANDROID_MCP.md)

Use `js` to parse and filter tool output and query connected apps with embedded QuickJS. Use `apps/batch` for a fixed sequence of app calls with result bindings. [Scripting Control tools from MCP or Bash](docs/scripting.md)

An agent can ask to disconnect an active app integration. Control shows the app name and package on your phone. Choose **Allow** to switch off the integration and request provider revocation, or **Deny** to keep it connected. If the provider is unavailable, Control keeps the integration off and records that provider revocation is still unconfirmed. [Integration settings requests](docs/ANDROID_MCP.md#agent-requested-disconnection)

Use a recognized absolute path for automatic file routing. Automatic `cd` returns a file-only `ctx`. Select an explicit `mode` with `cd` to reuse the directory for commands under the original UID and current grants. [MCP protocol](native/bridge/PROTOCOL.md)

Android can restore an authorized background connection after a restart or app update. The tunnel can report status before the first unlock. After unlock, control rechecks the previously enabled targets and adds them as they become available. Shizuku must use the broker UID approved at Start. Current requests keep running when a target rejoins.

Previously admitted App control pauses while the screen is locked or Accessibility is reconnecting. It resumes after unlock and permission checks, without replaying input. Old UI references must be replaced with a new snapshot. Stop or revoking the Accessibility permission ends that admission; granting permission alone does not start a new session.

## Browser

Open the browser’s own Settings to toggle dark websites independently of the rest of Control. WebView uses a site’s dark theme when available and can darken eligible light pages.

For agent navigation, `ui/browsers` lists the connected browser and supported routes. Browser calls use the connected route by default. Pass `browser: "control"` for Control’s built-in browser, or a reported Android package for operations it supports. For a task that needs a login, use the browser where the user is already signed in.

On **Home**, tap **Apps** in the **Browser / Apps** button group. Each app folder can provide an `index.html` WebView page or a `drawing.ui` native form. A form can submit its fields to an approved Termux backend and display the reply. Apps can also request backend startup when Control restores an eligible background session after reboot. The built-in `local-apps` skill includes a working example. [Local app authoring](docs/scripting.md#local-browser-apps)

## Build

Linux, Android SDK Platform 37, Build Tools 37.0.0, NDK 29.0.14206865, Rust with `aarch64-linux-android`, Go 1.27.4, and Python 3 (`python3` on `PATH`) are required to build the Android client binaries. Gradle uses Git directly to fetch and verify the pinned Kotlin UI source dependency. [Kotlin UI pin](third_party/native-ui/source.properties)

The pin records the repository, exact revision, input count and SHA-256 hashes of every build input as sorted properties. Gradle checks the clean checkout, origin, revision, exact input file set and every digest on each settings evaluation. Downloads use a locked staging directory and are verified before publication under `$GRADLE_USER_HOME/caches/rc-kotlin-ui/<revision>` (normally `~/.gradle`). Offline builds require a valid cache. An invalid cache fails validation; move it aside and run Gradle online to fetch a fresh checkout. Native-ui preparation uses Git and the Gradle JVM. The pinned upstream library's `preBuild` requires `verifyReverbBrandPlate`, which runs `python3 -B scripts/generate_reverb_brand_plate.py --check` inside that external dependency checkout. Python 3 is therefore a host build prerequisite; Control tracks no Python files, and Topics uses the native Android runtime.

```sh
sh tunnel/build-android-runtime.sh build/control-openai-client
sh tunnel/build-android-cloudflared.sh build/control-cloudflare-client
./gradlew :app:testDebugUnitTest :app:lintRelease :app:assembleRelease \
  -PrcOpenAiRuntimeBundle="$PWD/build/control-openai-client" \
  -PrcCloudflareRuntimeBundle="$PWD/build/control-cloudflare-client"
```

Release builds require both Android connector bundles. The packaging task verifies their pinned hashes and includes the Android launcher and public notices. The app runs the selected connector. Configure credentials in the installed app. Use `node scripts/sign-preview.mjs --output-dir` with a fresh output directory and `--expected-certificate` for the current update signer. Signing requires local Node.js and `flock`. Signing and release audit reject bundled controller and ChatGPT credentials.

```sh
cargo test --locked --release --manifest-path native/bridge/Cargo.toml
```

## Develop in Termux

Enable Termux in control and start its tunnel. Run development commands through the
`termux` backend; Android, Shizuku and Root can use different users and files.

```sh
pkg install git gh rust nodejs ripgrep openjdk-25 python
gh auth login --hostname github.com --git-protocol https --web --skip-ssh-key
mkdir -p "$HOME/projects"
gh repo clone SmallThingz/control "$HOME/projects/control"
cd "$HOME/projects/control"
export JAVA_HOME="$(dirname "$(dirname "$(readlink -f "$(command -v java)")")")"
sh ./gradlew --version
cargo test --locked --manifest-path native/bridge/Cargo.toml -j 2
```

Approve the CLI's device code through GitHub's normal browser flow. Keep GitHub
credentials in Termux's private app storage, never in source or an APK. Configure
the checkout for authenticated HTTPS pushes and the project author:

```sh
git config --local --replace-all credential.https://github.com.helper ''
git config --local --add credential.https://github.com.helper '!gh auth git-credential'
git config --local user.name ItsMeSamey
git config --local user.email 92444995+ItsMeSamey@users.noreply.github.com
```

Include `Co-authored-by: Codex <codex@openai.com>` in agent-created commits.
The CLI may store its token as plaintext inside Termux's private configuration.

Set `JAVA_HOME` explicitly: the wrapper uses `which`, which may be absent even
when Termux has Java. Invoke the wrapper with Termux's `sh` rather than Android's
`/bin/sh`. The `file_cd` integration tests currently have a Linux-only compile
guard, so a passing Android test run does not include those four cases.

For an ARM64 Termux debug build and JVM tests:

```sh
pkg install openjdk-25 clang rust aapt2 aidl git curl unzip python
bash scripts/build-on-termux.sh
```

The helper verifies the official SDK and NDK archives and uses Termux's native
compiler, AAPT2 and AIDL. Its cache defaults to `.tmp/phone-build`. Debug builds
write `app/build/outputs/apk/debug/app-debug.apk` for UI testing. Both tunnel
clients and the launcher ship in release builds.

For a full on-phone release, supply the two verified bundle directories:

```sh
bash scripts/build-on-termux.sh :app:testDebugUnitTest :app:lintRelease :app:assembleRelease \
  -PrcOpenAiRuntimeBundle="$openai_bundle" \
  -PrcCloudflareRuntimeBundle="$cloudflare_bundle"
```

The release build verifies its packaged client, launcher and notice entries
and writes `app/build/outputs/apk/release/app-release-unsigned.apk`. Signing
an update requires the installed app's certificate.

[Protocol](native/bridge/PROTOCOL.md) · [Connector build instructions](tunnel/README.md)

# RC (Remote Control) bridge

`phone-bridge` serves Streamable HTTP MCP at `http://127.0.0.1:8766/mcp`. Route the separately authenticated tunnel only to this listener, preserving a loopback Host header. Supply `Authorization: Bearer <RC_MCP_TOKEN>` on every request. On its first paired operation, each MCP connection selects the first allowed PC in preference order `termux`, `android`, `shizuku`. Before pairing, `termux` is the offline preference and `allowed_targets` is empty. When the phone pairing changes, the existing client reports `target: null` until `select` binds it to an allowed target. `select` changes its logical PC and `invoke` queues one request. Use `request_status` with its returned `id` until a terminal receipt. `cancel` can withdraw an unclaimed request. Receipts and PC selection belong to the creating MCP session.

The Android app uses a second loopback listener at `http://127.0.0.1:8765`. Use JSON POST and `Authorization: Bearer <RC_PAIR_TOKEN>` on every operation. Both keys are independent 32-byte random secrets encoded as lowercase hex. The Android activity owns both listeners for ordinary local sessions. The app-control foreground service owns them in its separate mode. Both use `PhoneBridgeNative.start(mcpToken, pairToken)` and `stop()`. The standalone host binary uses the corresponding environment variables. An explicitly configured remote device client needs authenticated HTTPS to the phone listener.

For a standalone host process, set `RC_MCP_PORT` and `RC_PAIR_PORT` to distinct decimal ports in the range 1 through 65535 when the defaults are in use. Both listeners bind to `127.0.0.1`. Point the MCP client and phone pairing client at their corresponding ports. The Android JNI bridge uses its fixed app-local ports.

On Android, optionally select **Remember this new controller on this phone** before starting with a new local MCP bearer or existing bridge pairing. RC keeps one encrypted controller in private storage using Android Keystore. Choose its connection mode and use the normal local **Start session** to open it again. A new local session still creates a new device pairing key. Existing bridge profiles retain the exact saved origin. Each request still requires local approval. **Stop and forget controller** ends the current session and removes the saved credential.

| Route | JSON request | JSON response |
| --- | --- | --- |
| `/phone/session` | `{"targets":["termux","android"]}` | `{"session":"<opaque id>","workspace_unknown":true}` |
| `/phone/poll` | `{"session":"..."}` | `{"request":null}` or `{"request":{"id":"...","target":"android","action":"browser_open","url":"https://example.org/"}}` |
| `/phone/claim` | `{"session":"...","id":"..."}` | `{"ok":true,"remaining_ms":119500}` |
| `/phone/result` | `{"session":"...","id":"...","outcome":"completed"}` | `{"ok":true}` |
| `/phone/disconnect` | `{"session":"..."}` | `{"ok":true}` |

`remaining_ms` counts down from the original 120-second queue deadline. Account for time spent awaiting the claim response before starting a local review. Continue polling to maintain the separate session lease. `android_cua` exposes the attended Android actions through the same dispatcher as `invoke` after the MCP client selects `android`. Its `status` action reports the connection and selected PC.

`termux` supports `workspace_status` and `open_termux`. `android` supports `show_controls`, `browser_open` (HTTPS `url`), `browser_back`, `browser_forward`, `browser_reload`, and `browser_scroll` (`direction` of `up` or `down`). Display the exact action and URL for local approval. Poll returns the same pending ID until claim or cancellation. Claim once, after local approval, immediately before executing. HTTP 409 or an uncertain claim response must stop execution. Report `completed`, `needs_user`, `denied`, `cancelled`, `unavailable` or `failed`. A repeated identical result is idempotent. A manual Termux handoff uses `needs_user`. Poll inside 45 seconds to keep the session live. Requests expire after 120 seconds. Losing a claimed action yields `unknown`. IDs and receipts are ephemeral. Stopping the bridge discards them.

The Android PC also supports `browser_links` and `browser_follow`. A completed `browser_links` result includes a locally reviewed `snapshot` object with `origin` (HTTPS scheme and authority), `can_go_back`, `can_go_forward`, `ad_blocking` and `links`. Each of up to 12 links contains only a `label` (up to 100 characters) and an opaque lowercase hyphenated UUID `ref`. Submit that same `ref` in `browser_follow`. The bridge restricts refs to the last snapshot visible to that MCP session. Any subsequently claimed browser action clears the refs. The app independently rejects refs after local navigation or document changes and reports `unavailable`.

For `workspace_status`, the app reports `completed` only after the fixed `pwd` command returns a successful exit code and `/data/data/com.termux/files/home`. Its completed receipt then includes that path as `working_directory`. If Termux accepts the request but its result is missing or incomplete, the app reports `unknown` when the bridge advertises `workspace_unknown`. Older bridges receive `failed`, the legacy outcome for a workspace the app could not verify. The phone still shows that the command outcome is unknown. Expiring the one-shot result callback stops RC from waiting. Termux owns the subprocess. A lost connection before the controller reads its terminal receipt leaves the controller's outcome unknown.

MCP `status` returns `allowed_targets` from the paired foreground app. Select one of those PCs using `select`. The device supplies a nonempty subset of `termux`, `android`, `shizuku` at pairing. Older callers sending `{}` enable `termux` and `android`. Session admission and device approval are separate, and a target can report `unavailable` if its dependency or permission changes.

| PC | Action | Completed report field | Report contents |
| --- | --- | --- | --- |
| `android` | `execution_status` | `execution` | `app_uid` (unsigned integer), `su_visible`, `termux_installed` (visible in the current Android profile), `termux_permitted` (Android permission), `shizuku_state` (`unavailable`, `stopped`, `unsupported`, `permission_required`, `denied`, or `granted`) |
| `android` or `shizuku` | `shell_identity` | `identity` | `uid` (observed effective UID), `workspace_verified` (boolean), `workspace` (`app_files` on Android, `filesystem_root` on Shizuku) |
| `android` | `cdp_status` | `detail` | `adapter` (`rc_webview`), `enabled`, `ready` (boolean) |
| `android` | `cdp_open`, `cdp_back`, `cdp_forward`, `cdp_reload` | none | The optional adapter operates only on RC's opted-in foreground browser. `cdp_open` accepts a navigation destination in `url` using HTTPS. |

Include the report field alongside `id`, `session` and `outcome` on `/phone/result`. `request_status` returns the same field after completion. `su_visible` describes local visibility only. The `uid` from `shell_identity` is the identity observed for that action. The app reports `workspace_verified` after checking its fixed working directory. Capability changes require a fresh attended request.

Use `invoke` with `action: "shell_exec"` and `command` containing `executable`, `argv`, and `cwd` to request one command. Both paths must be absolute. `argv` is the list of arguments after the executable. For example, `{"action":"shell_exec","command":{"executable":"/system/bin/pwd","argv":[],"cwd":"/"}}`. RC shows the selected backend, reviewed UID, working directory, executable, and full escaped arguments before **Allow once**. RC passes those values to the selected backend. To choose a script interpreter explicitly, supply it as the executable and put the script in its arguments.

Android uses RC's app UID. Termux uses its existing `RUN_COMMAND` permission and external-app setting and applies its normal path, working-directory and interpreter rules. Shizuku requires a grant and Android shell UID 2000. RC uses the approved backend and its existing permissions. Every command requires its own foreground approval. RC checks the selected identity again at dispatch.

This action supports short commands. The observation lasts up to 30 seconds, or until the earlier claim deadline, and retains up to 2,048 UTF-8 bytes of output. An observed exit returns `completed` with `shell_result`, containing `uid`, `exit_code`, `output`, and `truncated`. A nonzero exit code remains visible. The output combines stdout and stderr. Termux sends these streams separately and RC reports stdout before stderr. If RC loses observation after dispatch, it reports `unknown` when the bridge can still receive the result. The command or its child processes may still be running.

## Control another app

This locally started mode uses the phone's existing RC listener with one selected app. Open **Control another app** in RC, enable the accessibility service and notifications through their Android settings, choose the app, and prepare or supply the paired client's MCP token. Tap **Start app control** and then **Open selected app**. The mode stays visible through an Android notification with a Stop action. Each request requires approval on the phone while the selected app is in focus.

The phone opens `/phone/session` with `targets: ["android"]` and `cross_app_package` set to the selected package name. Status reports that package while this mode owns the bridge.

Use `android_cua` with `action: "snapshot"` to request a locally reviewed list of supported visible controls. A completed receipt has `cross_app_snapshot.items`, each with `ref`, `label` and `actions`. Submit one listed `click`, `scroll_forward` or `scroll_backward` action with that `ref`. A reference belongs to the requesting MCP session and the last locally reviewed app window. References expire and are retired when the app window changes or when a new action is claimed. Request a fresh snapshot after a control action.

An Android action reports `completed` when Android acknowledges it. Recheck the app state if a visual change matters. An unobserved action can return `unknown`. The scoped mode uses accessibility semantics and its own protected review panel. Regular RC browser and shell requests use the ordinary local session mode.

Build with `cargo build --locked`. Run `cargo test --locked` with Python 3 available to exercise real Streamable HTTP and device routes on ephemeral loopback listeners. The bridge uses the official `rmcp` SDK and adapts the Streamable HTTP listener, service factory and bearer middleware pattern from `codex-free/src/bridge.rs` (see included MIT license).

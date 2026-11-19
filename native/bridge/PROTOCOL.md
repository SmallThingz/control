# RC (Remote Control) bridge

`phone-bridge` serves Streamable HTTP MCP at `http://127.0.0.1:8766/mcp`. Route the separately authenticated tunnel only to this listener, preserving a loopback Host header. Supply `Authorization: Bearer <RC_MCP_TOKEN>` on every request. On its first paired operation, each MCP connection selects the first allowed PC in preference order `termux`, `android`, `shizuku`. Before pairing, `termux` is the offline preference and `allowed_targets` is empty. When the phone pairing changes, the existing client reports `target: null` until `select` binds it to an allowed target. `select` changes its logical PC and `invoke` queues one request. Use `request_status` with its returned `id` until a terminal receipt. `cancel` can withdraw an unclaimed request. Receipts and PC selection belong to the creating MCP session.

The foreground app uses a second loopback listener at `http://127.0.0.1:8765`. Use JSON POST and `Authorization: Bearer <RC_PAIR_TOKEN>` on every operation. Both keys are independent 32-byte random secrets encoded as lowercase hex. The Android activity owns both listeners using `PhoneBridgeNative.start(mcpToken, pairToken)` and `stop()`. The standalone host binary uses the corresponding environment variables. An explicitly configured remote device client needs authenticated HTTPS to the phone listener.

For a standalone host process, set `RC_MCP_PORT` and `RC_PAIR_PORT` to distinct decimal ports in the range 1 through 65535 when the defaults are in use. Both listeners bind to `127.0.0.1`. Point the MCP client and phone pairing client at their corresponding ports. The Android JNI bridge uses its fixed app-local ports.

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
| `android` | `execution_status` | `execution` | `app_uid` (unsigned integer), `su_visible`, `termux_installed`, `termux_permitted` (boolean), `shizuku_state` (`unavailable`, `stopped`, `unsupported`, `permission_required`, `denied`, or `granted`) |
| `android` or `shizuku` | `shell_identity` | `identity` | `uid` (observed effective UID), `workspace_verified` (boolean), `workspace` (`app_files` on Android, `filesystem_root` on Shizuku) |
| `android` | `cdp_status` | `detail` | `adapter` (`rc_webview`), `enabled`, `ready` (boolean) |
| `android` | `cdp_open`, `cdp_back`, `cdp_forward`, `cdp_reload` | none | The optional adapter operates only on RC's opted-in foreground browser. `cdp_open` accepts a navigation destination in `url` using HTTPS. |

Include the report field alongside `id`, `session` and `outcome` on `/phone/result`. `request_status` returns the same field after completion. `su_visible` describes local visibility only. The `uid` from `shell_identity` is the identity observed for that action. The app reports `workspace_verified` after checking its fixed working directory. Capability changes require a fresh attended request.

Build with `cargo build --locked`. Run `cargo test --locked` with Python 3 available to exercise real Streamable HTTP and device routes on ephemeral loopback listeners. The bridge uses the official `rmcp` SDK and adapts the Streamable HTTP listener, service factory and bearer middleware pattern from `codex-free/src/bridge.rs` (see included MIT license).

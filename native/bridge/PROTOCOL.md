# control bridge

`phone-bridge` serves Streamable HTTP MCP at `http://127.0.0.1:8766/mcp`. Route the separately authenticated tunnel only to this listener, preserving a loopback Host header. Supply `Authorization: Bearer <RC_MCP_TOKEN>` on every request.

| MCP tool | Input |
| --- | --- |
| `mode` | Takes no arguments. Shows `connected`, `allowed_modes`, and `process_modes` or `app_control` when enabled. A live pairing also supplies `request_scope` and `request_time`. |
| `cd` | Supply `path` and either an explicit `mode` or an existing `ctx`. |
| `exec` | Supply `executable`, `argv`, and either `mode` with `cwd` or `ctx`. Optionally set `yield_ms` and `limit` for the first output page. |
| `interact` | Supply the private `run` key, an `op` of `read`, `write`, `eof`, or `stop`, and the fields required by that operation. |
| `fs` | Supply `op`, `path`, any fields required by the operation, and either `mode` or `ctx`. |
| `ui` | Supply an `action` and its parameters. `open_termux` uses Termux. The browser and focused app actions use Android. |
| `job` | Supply the returned `id`. `op` defaults to `get`. Use `op: "cancel"` to withdraw a request before claim. |

`mode` reports the currently authorized phone session on every call. `allowed_modes` is empty while disconnected. `process_modes` lists the enabled backends that can start and supervise a command.

`cd`, `exec`, `interact`, `fs`, and `ui` use the phone request queue. Queued submissions return a private `receipt_proof` by default. Supply both the returned `id` and `receipt_proof` to `job` across authenticated MCP sessions. The original MCP session can use `job` with the `id` alone. Set `receipt_continuation: false` to omit the proof from the submission reply. Set `cancel_continuation: true` on submission to get a separate `cancel_proof` for `job` with `op: "cancel"`. After claim, `job` only reports the request outcome. Use `interact` with `op: "stop"` to stop an owned process. A proof-based cancellation returns only `id` and `outcome` when the request is withdrawn or already terminal.

Keep each proof private. RC returns proofs in the successful submission reply. Proofs last up to five minutes from submission while the original phone pairing and request are retained. Phone disconnect, bridge restart, or receipt eviction ends proof access. If a receipt read fails temporarily, repeat the read using the original ID and proof.

For a submission you may need to recover, create and save a private `request_key` before calling `cd`, `exec`, `interact`, `fs`, or `ui`. Join the current `mode.request_scope`, the decimal `mode.request_time`, and 64 fresh random lowercase hexadecimal characters with dots. Generate the random part from 32 cryptographically random bytes. Use a new key for each intended action. If you lose the submission reply, repeat the same tool with the same key and the same argument values, including continuation flags. JSON object field order can differ. The original submission response is returned even if the job has since finished or been cancelled. Use `job` to read the current outcome.

RC accepts keys from the current phone pairing for 300 seconds from their `request_time`. It retains up to 2,048 successful keyed submissions per pairing. At capacity, existing keys can still recover their replies and new keyed submissions are rejected until entries expire. Invalid, expired, and previous-pairing keys are rejected before execution. A retained key cannot submit different arguments or a different tool. A replay does not extend the receipt, run, reference, or directory context lifetime. Keep the key private because it can recover the original capabilities. A lost reply to an unkeyed submission can leave the outcome unknown.

The bridge anchors `request_time` when the phone pairing starts. It uses the same monotonic clock for the request-key window, proof lifetimes, pairing lease, and request deadline. On Android and Linux these windows include suspend time. Other hosts use their platform monotonic clock, so sleep counts only when that clock includes it.

The Android app uses a second loopback listener at `http://127.0.0.1:8765`. Use JSON POST and `Authorization: Bearer <RC_PAIR_TOKEN>` on every operation. Both keys are independent 32-byte random secrets encoded as lowercase hex. The Android foreground service retains authorized background sessions and both listeners while control is away. Android uses `PhoneBridgeNative.start(mcpToken, pairToken)` and `stop()`. The standalone host binary uses the corresponding environment variables. An explicitly configured remote device client needs authenticated HTTPS to the phone listener.

For a standalone host process, set `RC_MCP_PORT` and `RC_PAIR_PORT` to distinct decimal ports in the range 1 through 65535 when the defaults are in use. Both listeners bind to `127.0.0.1`. Point the MCP client and phone pairing client at their corresponding ports. The Android JNI bridge uses its fixed app-local ports.

On Android, optionally select **Remember this new controller on this phone** before starting with a new local MCP bearer or existing bridge pairing. RC keeps one controller in app-private, device-protected storage so the tunnel can start before first unlock. The file is readable only by the app's UID, without an extra application encryption layer. Choose its connection mode and use the normal local **Start session** to open it again. A new local session still creates a new device pairing key. Existing bridge profiles retain the exact saved origin. Requests remain limited to the targets and control scope enabled for the current phone session. **Stop and forget controller** ends the current session and removes the saved credential.

| Route | JSON request | JSON response |
| --- | --- | --- |
| `/phone/session` | `{"targets":["termux","android"]}` | `{"session":"<opaque id>","workspace_unknown":true}` |
| `/phone/targets` | `{"session":"...","targets":["shizuku"]}` | `{"session":"...","targets":["termux","android","shizuku"]}` |
| `/phone/poll` | `{"session":"..."}` | `{"request":null}` or `{"request":{"id":"...","target":"android","action":"browser_open","url":"https://example.org/"}}` |
| `/phone/claim` | `{"session":"...","id":"..."}` | `{"ok":true,"remaining_ms":119500}` |
| `/phone/result` | `{"session":"...","id":"...","outcome":"completed"}` | `{"ok":true}` |
| `/phone/disconnect` | `{"session":"..."}` | `{"ok":true}` |

The phone adds only targets it previously authorized and has now revalidated. Repeating an addition returns the current target list for that same pairing. Any queued or claimed request, its receipt proof, and the MCP client's selected target remain in place.

The phone may include `process_modes` on `/phone/session` and `/phone/targets` to advertise process support for backends it has verified. The returned list is a subset of the current targets.

The phone includes its current `process_generation` on `/phone/poll` and can set an initial value on `/phone/session`. The initial value defaults to zero. When the phone closes every local worker because process ownership changed, it advances this counter. An authenticated advance retires the old run keys, cancels older process requests before claim, and resolves older claimed process requests as `unknown`. Completed receipts and other actions remain available. A poll with an older generation returns HTTP 409.

`remaining_ms` counts down from the original 120-second queue deadline. Account for time spent awaiting the claim response before starting a local review. Continue polling to maintain the separate session lease.

Poll returns the same pending ID until claim or cancellation. Claim once, after session-scope admission, immediately before executing. HTTP 409 or an uncertain claim response must stop execution. Report `completed`, `needs_user`, `denied`, `cancelled`, `unavailable` or `failed`. A repeated identical result is idempotent. A manual Termux handoff uses `needs_user`. Poll inside 45 seconds to keep the session live. Authenticated device calls with the most recently lease-expired pairing ID return HTTP 410 until a new pairing opens. An authorized on-device background service can establish a fresh pairing after unlock. Requests expire after 120 seconds. Lease loss cancels younger queued requests and makes claimed outcomes `unknown`. IDs and receipts are ephemeral. Stopping the bridge discards them.

## UI

Android supports `show_controls`, `browser_open` (HTTPS `url`), `browser_back`, `browser_forward`, `browser_reload`, and `browser_scroll` (`direction` of `up` or `down`). The optional browser adapter supports `cdp_status` (receipt `detail` with `adapter`, `enabled`, and `ready`), `cdp_open` (HTTPS `url`), `cdp_back`, `cdp_forward`, and `cdp_reload`.

A completed `browser_links` result includes a current `snapshot` with `origin`, `can_go_back`, `can_go_forward`, `ad_blocking`, and `links`. Each listed link has a `label` and an opaque `ref` for `browser_follow`. The app independently rejects refs after local navigation or document changes and reports `unavailable`.

The original MCP session can use the latest snapshot's advertised refs and actions. To use a reference after reconnecting, set `ref_continuation: true` when submitting `browser_links`, `browser_snapshot`, or `snapshot`. Read the snapshot with `job`, then send `snapshot_id`, the original `ref_proof`, and the chosen `ref` and action to `ui`. The proof authorizes only the refs and actions advertised by that latest snapshot. A claimed browser navigation or cross-app action clears the refs. A new snapshot replaces the previous one. Receipt and cancellation proofs grant separate authority.

## Commands and files

Use `cd` with an explicit `mode` and absolute `path`. Keep the private `ctx` returned with the submission. Check `job` for a completed `file_result` with `status: "ok"` and the physical `cwd` before using `ctx`. A failed, cancelled or expired `cd` produces no usable context.

Supply `ctx` on a later `exec`, `fs`, or `cd` call, including after an MCP reconnect. A relative `fs` or `cd` path starts in the verified directory. An absolute path starts at the filesystem root. Another `cd` issues a new context and the earlier context remains usable while retained. RC retains at most the latest 128 successful contexts for the active pairing. A phone Stop, lease loss, bridge restart, or change in the observed backend UID invalidates the affected contexts. RC reopens the recorded path for each operation, so removal or replacement of the directory can affect later operations. Keep `ctx` private. Its bearer authority is separate from the job ID and receipt and cancellation proofs.

Use `exec` with an absolute `executable` and `argv` containing the arguments that follow it. To choose the working directory explicitly, supply both `mode` and absolute `cwd`. For example, `{"mode":"android","executable":"/system/bin/id","argv":["-u"],"cwd":"/"}`. When using `ctx`, omit both `mode` and `cwd`. RC checks the contextual UID before dispatch.

Android uses RC's app UID. Termux uses its existing `RUN_COMMAND` permission and external-app setting. Shizuku requires its ordinary grant and runs as the broker UID approved at Start, either root (UID 0) or Android shell (UID 2000). Enable Shizuku again and start a new session to use a different mode. The `root` mode requires a verified, ordinary app-authorized `su` grant (UID 0). Termux is admitted after a RUN_COMMAND callback probe verifies its access. Browser debugging requires Android shell (UID 2000).

`exec` returns a queued request ID and a private `run` key on submission. Use `job` to read the initial output in `process_result`. `yield_ms` caps the initial observation window, with a default of 1,000 milliseconds and a maximum of 5,000. Observation ends when RC first sees output or a process exit, or when the window expires. The initial page includes an exit code or signal only if RC has already observed the exit. Use `interact` to read further output or check the exit status after the first page. `limit` sets the page size in child bytes from 4 to 16,384, with a default of 8,192. Multiple processes can remain active while the bridge serializes individual requests.

- `interact` with `op: "read"` takes a `cursor` and optional `limit`. Use zero to start or a prior page's `next_cursor` to continue. `text` combines stdout and stderr. Cursors count source bytes, including bytes rendered as a UTF-8 replacement character. `lost_before` is the oldest retained byte. If your requested cursor is older, the page starts at `lost_before`. RC retains up to 64 KiB of output per runner. `running` describes the command and `output_closed` describes the output stream. Read after exit to drain retained output.
- `write` takes `seq` and UTF-8 `text` up to 16,384 bytes. `eof` takes `seq` and closes child stdin. Use sequences starting at zero and increment by one after acceptance. `ack` means the worker accepted the input. Read output state for `accepted_seq`, `delivered_seq`, and `input_error`. If you lose the latest input receipt while the run is still active, repeat the same sequence and payload.
- `stop` closes the owned process and returns an observed `stopped` result. A queued launch can be cancelled with its run key. While startup is claimed, `read` returns its request state. If `stop` reports claimed startup, retry once the launch has a receipt.

Keep `run` private. The original `exec` reply alone returns it. It works across authenticated MCP reconnects during the same phone pairing. `process_result` carries the runner's public `runner_id` and the verified `uid`. Job proofs authorize receipt reads and queue cancellation independently of the run key. Phone Stop, a lost pairing, or a changed backend UID revokes access to affected run keys. If the phone loses the worker during an interaction, the job reports `unknown` and the run key is retired. The bridge retains at most 16 entries and can discard the oldest completed entry when starting another process.

The phone receives `process_start` with `process: {executable, argv, cwd, yield_ms, limit}`. Follow-up actions use `process_io` with `process: {runner_id, op, ...parameters}`. `runner_id` is the launch job ID. Both actions have a top-level `process_generation`. Every follow-up and any contextual launch also carries a top-level `expected_uid` to check before dispatch. On `/phone/result` the phone echoes the request's `process_generation`, including for outcomes without a report. Results from an earlier generation return HTTP 409 after the phone advances the scope. For completed requests the phone also supplies `process_result: {runner_id, uid, type, ...fields}`. A successful launch returns `type: "started"` with initial read fields. Follow-ups return `read`, `ack`, `stopped`, or an operation-specific `error`. The bridge validates the runner, operation, UID, and cursor or sequence before accepting a receipt.

`fs` requires an absolute `path` with explicit `mode` and accepts relative paths with `ctx`. It operates with the same locally enabled execution identity. `read` uses byte `offset` and `limit` and returns UTF-8 `text`, the full-file `sha256`, and `next_offset` when more bytes remain. The default is 8,192 bytes and the maximum is 16,384. `list` uses entry `offset` and `limit` and returns `entries` and `next_offset` when more entries remain. The default is 16 entries and the maximum is 64. The response may end a page early to fit the available encoded result size. `write` takes complete `text` plus `expected_sha256`. Use `missing` to create a file only if absent. `patch` takes `old_text`, `new_text`, and the current full-file `expected_sha256`. It requires exactly one match. Read the current file and hash before changing it.

The phone receives file actions through `/phone/poll` as `action: "file_op"` with the validated parameters in `file`. A completed result includes `file_result` with the observed `uid`, `op`, and `status`. The result carries the operation-specific fields on `ok` or an error code on `error`. The phone includes this field alongside `id`, `session`, and `outcome` on `/phone/result`. The bridge returns it through `job`.

For `cd`, the internal `file` request contains `op: "cd"`, `path`, and `cwd`. Its successful `file_result` includes the physical `cwd`. A contextual shell or file request also includes the top-level `expected_uid` field. The phone checks that value against the current backend identity before running and returns `unavailable` if the identity cannot be verified.

`ui` also supports `browser_snapshot` for ordinary visible main-document form controls in the foreground RC browser. Its `browser_controls` receipt includes `origin` and `items` with `ref`, `label`, and advertised `actions`. Field values stay inside the WebView. Use `browser_fill` plus `text`, `browser_click`, or `browser_enter` with the current matching ref.

`browser_fill` sends the page's `input` and `change` events. The page may react to edits, including by submitting a form. A `completed` fill receipt confirms the replacement was still present after synchronous handlers returned. `browser_enter` attempts implicit form submission from a supported single-line field. It activates the form's default submit button when present or requests submission for an eligible form without one. A `completed` Enter receipt confirms dispatch of the attempt. Validation and page handlers determine whether submission proceeds.

Snapshots and actions use the existing admitted Android session and foreground focus, without an additional app confirmation. If observation expires after renderer input was dispatched, its effect is reported as `unknown`. Expiry before dispatch is `cancelled`. Visible password fields and controls tagged for payment/OTP credentials block this form-control snapshot. Document, visibility, field-value, or content changes invalidate it. The browser runs only its fixed operations. `ref_continuation` can be requested for `browser_snapshot` just as for other snapshots.

## Control the focused app

Enable **App control** and its notification permission from Control Settings. **Start** in Control opens one pairing for the locally enabled targets. When Android is enabled and both permissions are granted, the pairing also supports accessibility actions in the eligible foreground app. The notification provides a Stop action. Screen lock, permission loss, or Stop revokes app control.

The phone includes `app_control: true` alongside `targets` on `/phone/session`. `mode` reports the capability while the pairing supports it.

When screen-off ends App control on an authorized background pairing, the device sends `POST /phone/revoke_app_control` with its current `session` ID. The response contains `app_control: false`. This operation is idempotent and can only withdraw authority. It retires the current UI references, cancels pending visible actions and records claimed visible actions as `unknown`. The pairing keeps its existing shell targets, runs and working directories for the remainder of its lease. App control requires a new visible Start. Stop from either notification ends the matching background grant.

Use `ui` with `action: "snapshot"` to get the supported visible controls. Its terminal receipt contains `cross_app_snapshot.items` with `ref`, `label`, and `actions`. Use a listed `click`, `scroll_forward`, `scroll_backward`, `set_text`, or `press_enter` with that ref. `set_text` takes replacement `text` (up to 4,096 characters) and does not submit. `press_enter` is offered only when Android advertises IME Enter for that ordinary editable control (Android 11 or later). Field values are omitted from shared labels. A separate System navigation ref advertises `back`, `home`, and `recents`; these use normal Accessibility global navigation only after rechecking the same eligible app window. Focus, package or window changes invalidate it. Control rejects protected OS surfaces and visible password or accessibility-sensitive windows. Request a fresh snapshot after an action.

Android acknowledgement is reported as `completed`. An interrupted or unobserved action can return `unknown`. Recheck the app state before claiming a visible change.

Build with `cargo build --locked`. Run `cargo test --locked` with Python 3 available to exercise real Streamable HTTP and device routes on ephemeral loopback listeners. The bridge uses the official `rmcp` SDK and adapts the Streamable HTTP listener, service factory and bearer middleware pattern from `codex-free/src/bridge.rs` (see included MIT license).

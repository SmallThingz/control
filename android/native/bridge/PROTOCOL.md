# control bridge

`phone-bridge` serves Streamable HTTP MCP at `http://127.0.0.1:8766/mcp` by default. A tunnel forwards only to this listener and preserves its loopback Host header. In Local mode, set `RC_MCP_HOST` to an IPv4 address assigned to the host and `RC_MCP_PORT` to its listening port. If clients connect through a port forward or HTTPS proxy, `RC_MCP_PUBLIC_ORIGIN` registers the external origin they use, including its port when nonstandard. Supply `Authorization: Bearer <RC_MCP_TOKEN>` on each Local request. The separate device pairing listener is always on loopback.

The public bridge supports MCP `2026-07-28` through `server/discover` and per-request protocol metadata. It rejects `initialize` and the retired revisions `2024-11-05`, `2025-03-26`, `2025-06-18` and `2025-11-25`.

For a stateless `tools/call`, send the bearer and the headers `MCP-Protocol-Version: 2026-07-28`, `Mcp-Method: tools/call` and `Mcp-Name` matching `params.name`. Include `io.modelcontextprotocol/protocolVersion`, `io.modelcontextprotocol/clientInfo`, and `io.modelcontextprotocol/clientCapabilities` in `params._meta` on every request. Each POST has its own MCP owner. Save the submission’s `id` and default `receipt_proof`, then pass both to `job` on later reads. To allow pre-claim cancellation from a later POST, request and retain `cancel_proof` using `cancel_continuation: true`.

| MCP tool | Input |
| --- | --- |
| `mode` | Takes no arguments. Shows `connected` and `allowed_modes`. It also shows `process_modes` and `app_control` when available. A live pairing supplies `request_scope` and `request_time`. |
| `cd` | Supply a recognized absolute `path` for automatic routing, or select an explicit `mode` or existing `ctx`. |
| `exec` | Supply `executable`, `argv`, and either `mode` with `cwd` or an exec-eligible `ctx`. Optionally set `yield_ms` and `limit` for the first output page. |
| `interact` | Supply the private `run` key, an `op` of `read`, `write`, `eof`, or `stop`, and the fields required by that operation. |
| `read` | Supply `path`. Optionally supply `offset` and `limit`. |
| `write` | Supply `path`, complete `text` and `expected_sha256`. |
| `patch` | Supply `path`, `old_text`, `new_text` and `expected_sha256`. |
| `mcp_get` | Without `mode`, list static MCP sources; supply `name` as a source or `source/tool`, and set `show_tools` for full source schemas. With `mode: "active"` or `"inactive"`, queue Android plugin discovery and read its result with `job`. Omit `name` with `mode`; only active discovery supports `show_tools: true`. |
| `mcp` | Supply `source`, `tool`, and its optional `arguments` object. Only `files/upload` takes a top-level native `file` attachment. |
| `job` | Supply the returned `id` and `receipt_proof` to read a job. Use `op: "cancel"` with the `id` and `cancel_proof` to withdraw it before claim. |

`mode` reports the currently authorized phone session on every call. `allowed_modes` is empty while disconnected. Recognized absolute file paths support automatic routing. For explicit routing, select a backend from `allowed_modes` for `cd`, `read`, `write`, `patch`, and tools in the `files` source, or from `process_modes` for `exec`.

Direct command and file operations and most tools called through `mcp` use the phone request queue. Put submission options in the nested `arguments` object for `mcp`. Use `job` with `op: "get"` to read the current outcome and the full result once available. A receipt with `outcome: "completed"` can still report an operation error in `file_result.status`, `process_result.type`, or `mcp_result.status`. Queued submissions return a private `receipt_proof` by default. Supply both the returned `id` and `receipt_proof` to `job`. Setting `receipt_continuation: false` forfeits subsequent receipt reads, including by the submitting client. Set `cancel_continuation: true` on submission to get a separate `cancel_proof` for `job` with `op: "cancel"`. Cancellation refuses while the phone has claimed the request. Use `interact` with `op: "stop"` to stop an owned process. A proof-based cancellation returns only `id` and `outcome` when the request is withdrawn or already terminal.

Keep each proof private. RC returns proofs in the successful submission reply. Proofs last up to five minutes from submission while the original phone pairing and request are retained. Phone disconnect, bridge restart, or receipt eviction ends proof access. If a receipt read fails temporarily, repeat the read using the original ID and proof.

For a queued submission you may need to recover, create and save a private `request_key` before calling the tool. Join the current `mode.request_scope`, the decimal `mode.request_time`, and 64 fresh random lowercase hexadecimal characters with dots. Generate the random part from 32 cryptographically random bytes. Use a new key for each intended action. If you lose the submission reply, repeat the same tool with the same key and the same argument values, including continuation flags and every field of the native attachment for `files/upload`. JSON object field order can differ. A host-refreshed attachment URL changes the arguments and cannot recover the original reply. The original submission response is returned even if the job has since finished or been cancelled. Use `job` to read the current outcome.

RC accepts keys from the current phone pairing for 300 seconds from their `request_time`. It retains successful keyed submission replies for the same window within that pairing. Invalid, expired, and previous-pairing keys are rejected before execution. A retained key cannot submit different arguments or a different tool. A replay does not extend the receipt, run, reference, or directory context lifetime. Keep the key private because it can recover the original capabilities. A lost reply to an unkeyed submission can leave the outcome unknown.

Keyed recovery has a separate per-pairing limit of 8,192 keys and 8 MiB of charged storage, including submissions awaiting dispatch completion. Each key charges 256 bytes of metadata plus its compact JSON reply; before dispatch it reserves 32 KiB for the reply. Of the total capacity, 256 keys and 512 KiB are reserved for `interact` with `op: "read"` or `op: "stop"`. These are charged-storage limits, not a total process-memory limit. A new key that cannot fit returns the tool error `Request key recovery capacity reached; retry after pending submissions finish or earlier keys expire` before accepting work, reusing a job, or changing its capabilities. Existing matching, unexpired keys still replay at capacity. Accepted replies are never evicted to admit new keys. Failed dispatch releases its reservation; expired replies release their charge at the next valid key check, and ending the pairing discards its cache. A replay does not renew the key's expiry. Reads and stops can exhaust their reserved headroom too; wait for capacity and obtain a fresh key if the rejected key expires. Ordinary job receipt reads through `job` do not consume this cache.

The bridge anchors `request_time` when the phone pairing starts. It uses the same monotonic clock for the request-key window, proof lifetimes, pairing lease, and request deadline. On Android and Linux these windows include suspend time. Other hosts use their platform monotonic clock, so sleep counts only when that clock includes it.

The Android app uses a second loopback listener at `http://127.0.0.1:8765`. Use JSON POST and `Authorization: Bearer <RC_PAIR_TOKEN>` on every operation. Both keys are independent 32-byte random secrets encoded as lowercase hex. The Android foreground service retains authorized background sessions and both listeners while control is away. Android uses `PhoneBridgeNative.start(mcpToken, pairToken)` and `stop()`. The standalone host binary uses the corresponding environment variables. An explicitly configured remote device client needs authenticated HTTPS to the phone listener.

For a standalone host process, `RC_MCP_PORT` and `RC_PAIR_PORT` override the default ports. They must be distinct decimal values from 1 through 65535. Local mode requires an MCP port from 1024 through 65535. Android uses the configured Local MCP port and the build variant’s fixed pairing port. Point the MCP client at the listener or its configured public origin and the pairing client at its loopback port.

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

A bridge that supports command admission diagnostics returns `command_admission: true` from `/phone/session`. The phone may then include one of `ready_foreground`, `ready_background`, `user_locked`, `screen_locked`, `background_unavailable`, or `presentation_unavailable` as `command_admission` on an authenticated poll. Mode reports the latest sample for up to five seconds. A poll without the field clears the sample. This status describes the phone's general command admission and does not verify an individual target or request. The connection and enabled backends remain independently reported.

The phone may include `process_modes` on `/phone/session` and `/phone/targets` to advertise process support for backends it has verified. The returned list is a subset of the current targets.

A bridge that accepts the optional process capture disposition returns `process_output_end_v1: true` from `/phone/session`. The phone only includes `output_end` in `started` and `read` results to a bridge advertising that capability.

The phone includes its current `process_generation` on `/phone/poll` and can set an initial value on `/phone/session`. The initial value defaults to zero. When the phone closes every local worker because process ownership changed, it advances this counter. An authenticated advance retires the old run keys, cancels older process requests before claim, and resolves older claimed process requests as `unknown`. Completed receipts and other actions remain available. A poll with an older generation returns HTTP 409.

The on-device app can include `process_observations` on an authenticated poll with its current `process_generation`, within the request byte limit. Events identify a helper-owned run as `finished` or `retired`. After the child exits and closes its output pipe, the app takes the bounded output snapshot and the worker exits. Unread bytes remain available for the same authorized run without a worker process or socket. If the status channel fails, the app automatically attempts read-only output recovery over the existing ordered control channel. A live response or a partial-response timeout preserves the worker and pending reply; a validated completed snapshot releases the worker without requiring a controller read. A closed, empty read at the confirmed contiguous cursor releases the snapshot once the bridge accepts the receipt. A retired event withdraws a previously revoked handle after its status channel settles or closes. The event carries no process outcome.

For ordinary tool jobs, `remaining_ms` counts down from the original 120-second queue deadline. Provider-consent offers and claims have no `remaining_ms` and no consent timeout. Continue polling to maintain the separate authenticated session lease.

Poll returns the same pending ID until claim or cancellation. Claim once, after session-scope admission, immediately before executing. HTTP 409 or an uncertain claim response must stop execution. Report `completed`, `needs_user`, `denied`, `cancelled`, `unavailable` or `failed`. A repeated identical result is idempotent. A manual Termux handoff uses `needs_user`. Poll inside 45 seconds to keep the session live. Authenticated device calls with the most recently lease-expired pairing ID return HTTP 410 until a new pairing opens. An authorized on-device background service can establish a fresh pairing after unlock. Ordinary tool jobs expire after 120 seconds; provider-consent jobs do not. Lease loss cancels younger queued requests and makes claimed outcomes `unknown`. IDs and receipts are ephemeral. Stopping the bridge discards them.

## Binary files and images

Discover `files` with `mcp_get`. Call `upload`, `download`, or `image` with `mcp` using `source: "files"`. Supply a recognized absolute `path` in `arguments` for automatic routing. Explicit `mode` or `ctx` is also supported.

`upload` imports a workspace attachment through the top-level `mcp.file` parameter. Use a client that supports `openai/fileParams`. The tool accepts up to 100 MiB in one attachment. The default guard, `missing`, creates a new file. For an existing file, supply its current SHA-256 as `expected_sha256`. The helper writes into a temporary file in the destination directory, verifies the received bytes and publishes with an atomic rename. The completed `file_result` reports the byte count and SHA-256.

`download` and `image` require the phone-hosted MCP server. `download` snapshots up to 100 MiB from a selected backend. A successful `job` returns the snapshot's name, size and SHA-256 plus an MCP resource link. The client fetches its binary content with `resources/read`. The link requires the active pairing, originating backend authorization and the retained receipt. It is available for up to five minutes. The 256 MiB snapshot cache rejects new snapshots when full and keeps previously approved links available until expiry. Clients that cannot open MCP resource links need host integration for workspace downloads. Binary transfers use the remainder of the 120-second request window after claim. An established binary connection permits up to 30 seconds of idle I/O within that window. Text file operations keep a 30-second backend observation limit.

`image` supports PNG, JPEG, GIF, BMP and WebP up to 5 MiB. A successful `job` sends a native MCP image block with the photograph's original bytes and metadata. The internal job operation name is `cat_image`.

If a completed `download` or `image` receipt cannot deliver its snapshot, `job` keeps its original `id` and `outcome`. The MCP reply sets `isError: true` and its JSON receipt reports `file_result.status: "error"` with an error code and message. Reading an unavailable resource link with `resources/read` returns MCP `resource_not_found`.

## Android MCP providers

Discover the static `apps` tool catalog with `mcp_get(name: "apps")`, or queue installed integration discovery with `mcp_get(mode: "active" | "inactive")`. Explicit-mode discovery and `apps` operations require a current authenticated Control pairing that uses the on-device MCP bearer and has the Android target enabled. Call provider tools with `mcp` using `source: "apps"`; the app requires a separately authorized provider with local enablement. Existing external bridge pairings cannot route provider requests. The Control bridge's upstream MCP session continues to use its existing Streamable HTTP lifecycle. Control negotiates the provider's Android Binder profile separately. See the [Android MCP provider profile](../../docs/ANDROID_MCP.md) and [plugin discovery contract v1 with adopter examples](../../docs/ANDROID_MCP_PLUGIN_DISCOVERY.md).

### Plugin discovery v1

`mcp_get.mode` is an optional string enum with exactly `active` and `inactive`. `show_tools` is a boolean defaulting to `false`. Reject `name` together with `mode`, invalid modes or option types, unknown discovery options, and `mode: "inactive"` with `show_tools: true`. Legacy calls without `mode`, including named source/tool calls and `show_tools` schema discovery, keep their existing static results and do not queue Android discovery.

Explicit-mode calls queue `action: "mcp_provider"` with `provider_request: {"op":"plugins","mode":"active","show_tools":false}` (or mode `inactive`). Read the returned job ID with `job`; retain the initial private receipt proof for reads across authenticated MCP sessions. Successful completion requires `outcome: "completed"` and `mcp_result: {"op":"plugins","status":"ok","value":...}`. A completed receipt can instead contain an operation error.

The successful `value` has exactly `{"mode":"active"|"inactive","providers":[...]}`, with mode matching the request and at most 32 providers:

| Requested view | Exact provider row fields |
| --- | --- |
| Active, `show_tools: false` or omitted | `id`, `label`, `description`, `route_ref` |
| Active, `show_tools: true` | `id`, `label`, `description`, `route_ref`, `tools` |
| Inactive | `id`, `label`, `description`; no route or tool capability |

Nested `tools` has exactly `tools: [...]` and optional `nextCursor`; it must omit `resultType`. The bridge rejects other nested keys and adds `resultType: "complete"` only to an internal copy for the existing tools validator. Standalone `apps/tools` results retain `resultType: "complete"` on the wire. The nested object is not a bare array or a new direct route. Use `apps/tools` with the provider, current route, and cursor for subsequent pages. The aggregate result still must fit the existing 16 KiB serialized UTF-8 JSON ceiling, including the result wrapper; requesting tools does not increase that allowance.

Active means an existing Control opt-in for the current installation, a current generation route, and a provider that currently grants access. Inactive means installed eligible providers excluding that authorized set, including enabled providers that deny access or are unavailable. Recheck active routes at publication, including after fetching tools. Separate discovery calls can observe changes in authorization or installation. Discovery never opts in or requests consent and never binds disabled providers merely to fetch descriptions.

Descriptions come from the provider service's standard `android:description` resource. SDK 37 has no `ServiceInfo.loadDescription`: read `service.descriptionRes` and, when nonzero, call `packageManager.getText(service.packageName, service.descriptionRes, service.applicationInfo)`. A zero resource ID or null text becomes `""`. Collapse Unicode whitespace to single ASCII spaces, remove other ISO controls and bidi formatting characters U+202A–U+202E/U+2066–U+2069, trim, and truncate at full Unicode code points to at most 500 characters and 512 UTF-8 bytes (whichever limit is reached first). Characters are Unicode code points, not UTF-16 code units. Ingestion examines at most the first 4096 UTF-16 code units directly from the resource without copying the entire resource; text beyond this prefix is omitted. Outgoing provider metadata is normalized again, and bridge validation enforces both output limits. Preserve existing label behavior with a 256-byte UTF-8 wire cap. Provider text is untrusted plain text: do not interpret links, commands, or embedded instructions.

### Existing apps operations and connection consent

- `discover` lists up to 32 discovered Android integrations with `id`, `label`, `description`, and a local `enabled` flag. This legacy catalog operation does not contact the provider or issue a route; its enablement flag alone does not establish active membership.
- `request_enable` takes a discovered `provider` ID. The authenticated phone poll carries `provider_consent_offer: {request}` alongside the independent command slot. The job enters `awaiting_provider_consent`. The request carries the original job ID, Android target and provider request. Consent has no time-based deadline, before or after claim; a consent claim returns `{"ok":true}`.
- `request_disable` takes the active integration’s `provider` and current `route_ref`. Control uses the same foreground offer and claim flow, then asks the user to turn off that integration in a Control-owned dialog. A matching successful `request_disable` receipt contains exactly `{"provider":"<requested provider>","enabled":false}` in `value`. Failures use the standard error receipt.
- The phone claims the offered ID under the current pairing and enabled App control admission before showing the consent dialog. For enable, the provider owns the dialog. A claim records dispatch. The phone checks the provider identity and consent outcome before submitting a successful result. A rejection ends the job. Suspension or revocation retires pending work and makes an outstanding claimed outcome unknown.
- `providers` lists enabled providers whose on-device app grants access. The job returns `mcp_result.value.providers` with `id`, `label`, `description`, and `route_ref` for each one. A successful enable receipt reports `enabled: true` only after Control verifies provider access and saves local opt-in. Fetch routes using `providers` or active plugin discovery after enablement.
- `tools` takes `provider` (the provider ID) and that provider's `route_ref`. Supply the previous `nextCursor` as `cursor` for another page. The job returns the provider's tool definitions and next cursor.
- `call` takes the same `provider` and `route_ref`, an advertised `tool`, and an optional `arguments` object. The job returns the provider's complete tool result. Check `value.isError` for an error returned by the tool.

Each row in a `providers`, `discover`, or `plugins` result requires `description`. Send an empty string for missing manifest text. Each list accepts at most 32 entries with labels of at most 256 UTF-8 bytes. The `providers` and `discover` result envelope is `{"providers":[...]}`.

An inactive row can be used only to identify a connection request: `mcp(source: "apps", tool: "request_enable", arguments: {provider: id})`. The user decides in the provider-owned dialog. After successful consent, fetch a fresh active route and call `mcp(source: "apps", tool: "call", arguments: {provider: id, route_ref, tool, arguments})`. Provider IDs are not new MCP sources. The existing App control, signer/UID/installation, foreground/admission, generation, and denial checks remain required.

The route reference selects the provider's current installation and local enablement generation. Disabling or re-enabling the provider, changing its installed identity, or restarting Control invalidates earlier references. Use active plugin discovery or `apps/providers` again when an older reference fails. Receipt proofs do not revive routes. The provider rechecks access for each operation.

Provider requests use the standard Control queue, receipt proofs, request keys and cancellation before claim. A completed receipt contains `mcp_result` with `op` and `status: "ok"` plus `value`, or `status: "error"` plus a fixed error code. A provider request or receipt can contain at most 16 KiB of UTF-8 JSON in the Control bridge. An oversized response returns `provider_result_too_large`. A claimed call may have taken effect if its result is unavailable or access is lost. Control does not reissue it automatically.

One enable or disable job can be pending per pairing. A second unkeyed submission encounters the pending job. To recover the original submission receipt, retry with the identical request key and arguments, including after denial. They never redispatch a terminal job. Receipt and cancellation proofs keep their existing ownership, purpose and expiry.

Only the user can approve the change in the corresponding on-device dialog. The bridge rejects `approval_continuation` as an unknown argument on both new and replayed submissions. A call to `apps/respond_enable` returns the ordinary unknown-tool error.

## UI

Discover individual actions under `ui` with `mcp_get`. Use `mcp` with `source: "ui"` and the action as `tool`. Put action parameters in `arguments`. `open_termux` uses the Termux backend.

### Browser choice

Call `mcp` with `{"source":"ui","tool":"browsers"}` to read the current browser list directly. Each entry has an `id` and an `automation` capability. `connected` gives the default ID for this phone session, or null when no default is available. A ready, verified selected endpoint takes precedence over an enabled Control browser on the Android target. `selected_package` identifies the configured installed route even when its endpoint is offline.

Omit `arguments.browser` or pass `"connected"` to use the default. Pass `"control"` or an exact listed package ID to choose a browser for one call. When sign-in matters, choose the browser where the user is already signed in.

| Capability | Available operations |
| --- | --- |
| `visible_control` | Control's built-in browser actions while its presentation is authorized. |
| `connected_endpoint` | Supported CDP actions on the selected verified endpoint, subject to current authorization. |
| `selected_endpoint_requires_authorization` | The selected route must pass its existing endpoint and access checks before automation can run. |
| `open_only` | `browser_open` or `cdp_open` with an HTTPS URL. Control must be visible and focused. |
| `unavailable` | No browser action on this route. |

For example, if discovery lists `org.example.browser` as `open_only`, send `{"source":"ui","tool":"browser_open","arguments":{"browser":"org.example.browser","url":"https://example.org/"}}` and read the job receipt. Android resolves the public browsable HTTPS handler again and opens the URL in that exact package. A completed receipt confirms the handoff. Tab inspection, input and navigation history require an automation-capable route.

Android supports `show_controls`, `browser_open` (HTTPS `url`), `browser_back`, `browser_forward`, `browser_reload`, and `browser_scroll` (`direction` of `up` or `down`). The selected CDP browser supports `cdp_status` (receipt `detail` with `adapter`, `enabled`, and `ready`), `cdp_open` (HTTPS `url`), `cdp_back`, `cdp_forward`, and `cdp_reload`.

For an installed browser, `cdp_status` identifies the selected `package_name`. `cdp_tabs` returns up to 40 eligible tabs with their IDs, titles, and URLs in a `cdp_tabs` receipt capped at 24 KiB. `cdp_select` takes a `target_id` from that list. `cdp_open` creates and selects a new tab. Selection and successful navigation return `cdp_selection` with `selected_target`. Installed-browser operations can use the live background command lease and require the selected browser's verified CDP endpoint and current Shizuku permission.

A bridge advertises `cdp_backend_supported: true` in its `/phone/session` response. The phone then reports its committed selection on `/phone/poll` as `cdp_backend` with `package_name` (empty for the built-in browser) and the 32-hex `revision` of that selection. A bridge advertising `browser_catalog_supported: true` also accepts an optional `cdp_backend.catalog` containing `built_in`, `selected_ready`, and up to 64 public HTTPS handler package IDs in `packages`. Switching selection cancels queued browser work and marks claimed work unknown. Built-in browser CDP remains subject to visible-app admission.

A completed `browser_links` result includes a current `snapshot` with `origin`, `can_go_back`, `can_go_forward`, `ad_blocking`, and `links`. Each listed link has a `label` and an opaque `ref` for `browser_follow`. The app independently rejects refs after local navigation or document changes and reports `unavailable`.

To act on a reference from a later POST, set `ref_continuation: true` when submitting `browser_links`, `browser_snapshot`, or `snapshot`. Read the snapshot with `job`, then send `snapshot_id`, the original `ref_proof`, and the chosen `ref` in the nested `arguments` for the selected `ui` tool. The proof authorizes only the refs and actions advertised by that latest snapshot. A claimed browser navigation or cross-app action clears the refs. A new snapshot replaces the previous one. Receipt and cancellation proofs grant separate authority.

## Commands and files

Call `cd` with a recognized absolute `path` alone for a file-only context. To obtain an exec-eligible context, supply an explicit `mode` and absolute `path`. Command execution requires the original UID and current backend grants. Keep the private `ctx` returned with the submission. Check `job` for a completed `file_result` with `status: "ok"` and the physical `cwd` before using `ctx`. A failed, cancelled or expired `cd` produces no usable context.

Reuse the private `ctx` for subsequent file operations, including after an MCP reconnect. For `exec`, use an exec-eligible context. A relative file or `cd` path starts in the verified directory. An absolute path starts at the filesystem root. Another `cd` issues a new context and the earlier context remains usable while retained. RC retains at most the latest 128 successful contexts for the active pairing. A phone Stop, lease loss, bridge restart, or change in the observed backend UID invalidates the affected contexts. RC reopens the recorded path for each operation, so removal or replacement of the directory can affect later operations. Keep `ctx` private. Its bearer authority is separate from the job ID and receipt and cancellation proofs.

Use `exec` with an absolute `executable` and `argv` containing the arguments that follow it. To choose the working directory explicitly, supply both `mode` and absolute `cwd`. For example, `{"mode":"android","executable":"/system/bin/id","argv":["-u"],"cwd":"/"}`. When using `ctx`, omit both `mode` and `cwd`. RC checks the contextual UID before dispatch.

Android uses RC's app UID. Termux uses its existing `RUN_COMMAND` permission and external-app setting. Shizuku requires its ordinary grant and runs as the broker UID approved at Start, either root (UID 0) or Android shell (UID 2000). Enable Shizuku again and start a new session to use a different mode. The `root` mode requires a verified, ordinary app-authorized `su` grant (UID 0). Termux is admitted after a RUN_COMMAND callback probe verifies its access. Browser debugging requires Android shell (UID 2000).

`exec` returns a queued request ID and a private `run` key on submission. Use `job` to read the initial output in `process_result`. `yield_ms` caps the initial observation window, with a default of 1,000 milliseconds and a maximum of 5,000. Observation ends when RC first sees output or a process exit, or when the window expires. Use `interact` to read further output or check the exit status after the first page. A completed `exec` or `read` job can still show a running command, a nonzero exit, or a signal. When `running` is `false`, check `exit_code` or `signal` for the command outcome. A successful exit has `exit_code: 0`. `limit` sets the page size in child bytes from 4 to 16,384, with a default of 8,192. Multiple processes can remain active while the bridge serializes individual requests.

- `interact` with `op: "read"` takes a `cursor` and optional `limit`. Use zero to start or a prior page's `next_cursor` to continue. `text` combines stdout and stderr. Cursors count source bytes, including bytes rendered as a UTF-8 replacement character. `lost_before` is the oldest retained byte. If your requested cursor is older, the page starts at `lost_before`. RC retains up to 64 KiB of output per runner. After exit, keep reading until `output_closed` is `true` and a page adds no bytes (`next_cursor` equals `cursor`).
- A closed page may report `output_end: "eof"` when the merged pipe reached EOF, or `output_end: "read_error"` when capture stopped on a read error. Both preserve the captured prefix and the actual child exit status. Treat an absent `output_end` on a closed page as legacy closure with the capture disposition unknown. Clean EOF does not establish that unread bytes were retained or distinguish stdout from stderr.
- `write` takes `seq` and nonempty UTF-8 `text` up to 16,384 bytes. `eof` takes `seq` and closes child stdin. Use sequences starting at zero and increment by one after acceptance. `ack` means the worker accepted the input. Read output state for `accepted_seq`, `delivered_seq`, and `input_error`. If you lose the latest input receipt while the run is still active, repeat the same sequence, operation, and payload.
- `stop` closes the owned process and returns an observed `stopped` result. A queued launch can be cancelled with its run key. While startup is claimed, `read` returns its request state. If `stop` reports claimed startup, retry once the launch has a receipt.

Keep `run` private. The original `exec` reply alone returns it. It works across authenticated MCP reconnects during the same phone pairing. `process_result` carries the runner’s public `runner_id` and verified `uid`. Job proofs authorize receipt reads and queue cancellation independently of the run key. Phone Stop, a lost pairing, or a changed backend UID revokes affected run keys. If interaction with a worker becomes uncertain, the job reports `unknown` and the run key is retired. Once the bridge accepts a confirmed drain, subsequent reads can retrieve the terminal status and final cursor from the paired bridge, and `stop` can close the handle. Previously returned output remains available in its retained job receipts.

**Complete each owned run: drain, then close its handle.** Keep an orchestration record with the exact private `run` key from that run's original `exec` reply, its `runner_id`, and its last accepted output cursor. Never substitute a public job ID, display label, another owner's key, or a key from an earlier pairing.

1. Consume the initial receipt and subsequent contiguous output pages. Record the command outcome and preserve needed output. Terminal drain means `running: false`, `output_closed: true`, and an accepted empty page at the covered cursor (`cursor == next_cursor == requested cursor`). Check `output_end` separately for the capture disposition. Sending `op: "eof"` closes stdin.
2. After that drain is confirmed, normally send `interact` with the same private `run` key and `op: "stop"`. Read its job receipt and require `outcome: "completed"`, `process_result.type: "stopped"`, and the matching `runner_id`. Retain the terminal and stop receipts. If this exact key instead returns `Unknown run` after you already preserved its accepted terminal drain, record the terminal run as closed with its handle no longer retained; do not invent a stop receipt or keep retrying stop. `Unknown run` alone, without the prior accepted drain, does not establish the command's outcome.
3. Keep live runs and unread output intact. Routine cleanup closes only your own proven terminal, drained handles; it is not a force-kill or a reason to stop another owner's work.

Draining releases the output reservation but normally retains a terminal handle for subsequent reads or stop. The pairing still permits at most 256 retained handles and 48 MiB of output reservations. Each undrained runner reserves 400 KiB, permitting 122 simultaneous output reservations. This accounts for a retained response payload or decoded output; it is not an RSS limit or a bound on transient parsing allocations. When an otherwise admissible new start needs a handle slot, the bridge recycles the oldest fully drained record that has no queued, awaiting-approval, or claimed I/O. This is pressure-based retention, not a timer or a fixed-duration guarantee. It never removes live or unread output merely because a process exited, and sends no signals. Normal stop also frees the handle and can complete from its retained terminal result without dispatching to a worker.

**Abandoned output.** At 122 occupied output slots, an idle phone poll can start reclaiming one finished run after 15 minutes without accepted interaction. The grace period starts at the first poll after confirmed exit or the latest accepted interaction. Live processes and runs with pending work are protected. Maintenance uses ordinary reads of up to 16 KiB, with the same UID and generation checks. It sends no signals. Only a confirmed closed empty page releases the reservation. A stalled read backs off for 30 seconds. The original command is never replayed.

Once maintenance starts, further reads return `Run output expired under capacity pressure`. Previously issued receipts keep their normal lifetime. The existing 256-handle pool bounds these expiry records. Use `stop` after cleanup for terminal status while the handle is retained. Save output and drain promptly to avoid losing unread bytes.

After recycling, a new `interact` using that old run key returns `Unknown run`. Existing job receipts, receipt proofs, and exact request-key replay retain their original recovery windows; recycling neither deletes them nor extends their expiry. A replay may therefore return the original submission and old run key even though that key no longer accepts new I/O. Recover the existing job receipt instead of treating the replay as a new launch. Job-receipt and UI-lease expiry do not themselves close run handles. If `exec` refuses capacity before returning an ID, it created no new run to clean up: reconcile only previously known owned handles, without replaying the refused command or enumerating foreign processes.

Control queues authorized requests and can dispatch independent workers concurrently. The bridge orders operations on the same runner and serializes commands that share phone presentation or request state. The operating system governs process creation. A worker that confirms the child could not be started returns a failed receipt with the `spawn_failed` process error.

An `exec` submission can include an `agent` label for the command transcript. Use 1–64 ASCII letters, digits, spaces, or `._/@-` characters, with no leading or trailing space. Control displays it as caller-reported and grants it no authority. Same-key retries include the label in their argument comparison. Job and run receipts carry the same fields as before.

The phone receives `process_start` with `process: {executable, argv, cwd, yield_ms, limit}` and optional `process.agent`. Follow-up actions use `process_io` with `process: {runner_id, op, ...parameters}`. `runner_id` is the launch job ID. Both actions have a top-level `process_generation`. Every follow-up and any contextual launch also carries a top-level `expected_uid` to check before dispatch. On `/phone/result` the phone echoes the request's `process_generation`, including for outcomes without a report. Results from an earlier generation return HTTP 409 after the phone advances the scope. For completed requests the phone also supplies `process_result: {runner_id, uid, type, ...fields}`. A successful launch returns `type: "started"` with initial read fields. Follow-ups return `read`, `ack`, `stopped`, or an operation-specific `error`. The bridge validates the runner, operation, UID, and cursor or sequence before accepting a receipt.

The direct `read`, `write`, and `patch` tools accept recognized absolute paths for automatic routing, absolute paths with explicit `mode`, and relative paths with `ctx`. They use the selected execution identity and support UTF-8 files up to 8 MiB. Use `exec` with the backend's `ls` for directory listings.

- `read` takes a byte `offset` at a UTF-8 character boundary and returns `text`, the full-file `sha256`, and `next_offset` when more bytes remain. Its `limit` defaults to 8,192 bytes and can range from 4 to 16,384. A page may end early to fit the encoded result.
- `write` takes complete `text` up to 32,768 UTF-8 bytes and `expected_sha256`. Use the current full-file hash to replace a file or `missing` to create it only if absent.
- `patch` takes nonempty `old_text`, `new_text`, and the current full-file `expected_sha256`. It requires exactly one match and at most 32,768 UTF-8 bytes in `old_text` and `new_text` combined. Read the current file and hash before changing it.

Use context with a private ctx from a successful cd to read project instructions. It finds the nearest .git marker (a directory or worktree file), then checks each directory from there down to the verified working directory. Outside a Git project it checks the working directory alone. In each directory, AGENTS.override.md takes precedence over AGENTS.md. Missing files are skipped, and access, file type, encoding, and size failures are returned explicitly. Symlinks are rejected for instruction files and working directory components.

Context returns UTF-8 text labeled by absolute source path, a SHA-256 of the complete text, and next_offset when more bytes remain. Use next_offset and the preceding sha256 as expected_sha256 to continue. Restart from offset zero if the result reports changed. The full context is capped at 8 MiB and an empty result means no instruction files were found. Use mode for current backend availability, skills for skill resources, and memory for notes and plan.

The phone receives file actions through `/phone/poll` as `action: "file_op"` with the validated parameters and the operation derived from the tool name in `file`. A completed result includes `file_result` with the observed `uid`, `op`, and `status`. The result carries the operation-specific fields on `ok` or an error code on `error`. The phone includes this field alongside `id`, `session`, and `outcome` on `/phone/result`. The bridge returns it through `job`.

For `cd`, the internal `file` request contains `op: "cd"`, `path`, and `cwd`. Its successful `file_result` includes the physical `cwd`. A contextual shell or file request also includes the top-level `expected_uid` field. The phone checks that value against the current backend identity before running and returns `unavailable` if the identity cannot be verified.

The `ui/browser_snapshot` tool supports snapshots for ordinary visible main-document form controls in the foreground RC browser. Its `browser_controls` receipt includes `origin` and `items` with `ref`, `label`, and advertised `actions`. Field values stay inside the WebView. Use `browser_fill` plus `text`, `browser_click`, or `browser_enter` with the current matching ref.

`browser_fill` sends the page's `input` and `change` events. The page may react to edits, including by submitting a form. A `completed` fill receipt confirms the replacement was still present after synchronous handlers returned. `browser_enter` attempts implicit form submission from a supported single-line field. It activates the form's default submit button when present or requests submission for an eligible form without one. A `completed` Enter receipt confirms dispatch of the attempt. Validation and page handlers determine whether submission proceeds.

Snapshots and actions use the existing admitted Android session and foreground focus, without an additional app confirmation. If observation expires after renderer input was dispatched, its effect is reported as `unknown`. Expiry before dispatch is `cancelled`. Visible password fields and controls tagged for payment/OTP credentials block this form-control snapshot. Document, visibility, field-value, or content changes invalidate it. The browser runs only its fixed operations. `ref_continuation` can be requested for `browser_snapshot` just as for other snapshots.

## Control the focused app

Enable **App control** and its notification permission from Control Settings. **Start** in Control opens one pairing for the locally enabled targets. When Android is enabled and both permissions are granted, the pairing also supports accessibility actions in the eligible foreground app. The notification provides a Stop action. Screen-off suspends App control on an authorized background pairing. OS permission loss and Stop end its authorization.

The phone includes `app_control: true` alongside `targets` on `/phone/session` when it admits App control. The device reply includes `app_control_epoch: 1` for an admitted pairing. When recovering the same previously admitted background grant, Android can also send `app_control_suspended: true` to await OS service readiness while shell targets reconnect. The response then contains `app_control: false` and `app_control_epoch: 1`. Initial suspension requires `app_control: true` and the Android target. A pairing opened without App control authorization has no epoch and cannot acquire it through the resume route. `mode` reports `app_control` while it is available.

An authenticated device can admit App control for an existing Android-enabled pairing by posting only its `session` to `/phone/admit_app_control`. Control waits for an unlocked Accessibility binding before requesting dormant admission. After its durable admission and readiness checks pass, it uses the existing resume transition. A first dormant admission leaves ordinary browser actions available. Permanent revocation blocks further admission in that pairing.

The authenticated device sends `POST /phone/suspend_app_control` and `POST /phone/resume_app_control` with the current `session` ID and `app_control_epoch`. Each transition returns `app_control` and the incremented epoch. Repeating the immediately preceding transition with its original epoch returns the same state. Stale epochs and unadmitted or permanently revoked sessions return HTTP 409. Before resuming, Android checks that the existing authorization still matches the controller, the screen is unlocked and the OS Accessibility service and notifications are available.

Suspension clears UI references, cancels queued visible requests and records claimed visible actions as `unknown`. It preserves terminal receipts and rejects later result submissions for earlier UI requests. New visible UI action requests are rejected during suspension. A provider-consent request may queue while App Control is suspended, but its claim still requires enabled App Control. Shell targets, runs and working directories stay in the same pairing. After resume, request a new snapshot before using refs. `POST /phone/revoke_app_control` with the current `session` ID permanently withdraws App control and returns `app_control: false`. Stop from either notification ends the matching background grant.

Call `mcp` with `source: "ui"` and `tool: "snapshot"` to get the supported visible controls. Its terminal receipt contains `cross_app_snapshot.items` with `ref`, `label`, and `actions`. Use a listed `click`, `scroll_forward`, `scroll_backward`, `set_text`, or `press_enter` with that ref. `set_text` takes replacement `text` (up to 4,096 characters) and does not submit. `press_enter` is offered only when Android advertises IME Enter for that ordinary editable control (Android 11 or later). Field values are omitted from shared labels. A separate System navigation ref advertises `back`, `home`, and `recents`; these use normal Accessibility global navigation only after rechecking the same eligible app window. Focus, package or window changes invalidate it. Control rejects protected OS surfaces and visible password or accessibility-sensitive windows. Request a fresh snapshot after an action.

Android acknowledgement is reported as `completed`. An interrupted or unobserved action can return `unknown`. Recheck the app state before claiming a visible change.

Build with `cargo build --locked`. Run `cargo test --locked` with Python 3 available to exercise real Streamable HTTP and device routes on ephemeral loopback listeners. The bridge uses the official `rmcp` SDK and adapts the Streamable HTTP listener, service factory and bearer middleware pattern from `codex-free/src/bridge.rs` (see included MIT license).

## App tools

`skills({})` lists app skills and the immutable `create-skills` and `local-apps` guides. Local apps are enabled by default. While `<APP_FILES_DIR>/.local-apps-disabled` exists, each catalog omits `local-apps` and direct reads of that skill fail. Set `name` to read a skill and use `resource` for a relative path within it. `offset` is a zero-based line number and `limit` caps the number of lines. Android supplies its actual app files directory. The editable `ui-testing` skill is provisioned once. Deleting it after provisioning leaves it deleted.

`memory({})` recalls the saved plan and sorted notes. Update a key with `key` and `value`. A whitespace-only value deletes that key. Notes share a 16,384-byte UTF-8 limit and are stored in app-private `memory.json`.

`messaging` runs the bundled topics engine in embedded CPython with an app-private SQLite database. An omitted action defaults to `ack` with a batch ID, `send` with text, `read` with a topic, or `list`. The authenticated controller supplies `_meta["openai/session"]` for conversation correlation. Messaging hashes it under a dedicated domain and requires it for requests. The Android bridge's `mode.openai_session_present` reports whether the metadata was present and usable. Sender labels only appear in message display.

A UI coordination lease follows the [coordination policy](../../docs/coordination-policy.md): the default and maximum interval are 60 seconds, and renewals cannot extend beyond 300 seconds from the original `started`. Renew before interval expiry; renewal never resets that original start or revives an expired lease. Release promptly and check current ownership/activity before further authorized UI input. Installing an APK and running non-UI `exec` commands do not require a UI lease; normal authorization still applies. UI leases are separate from the phone pairing lease and from process-handle cleanup above.

Pending inbox messages can appear as an extra content block after the original tool result. Acknowledge the batch after reading. Messaging replies have a three-second observation timeout. An operation already underway can still finish after timeout. Reconcile its outcome before retrying. Reuse the original `request_id` and arguments when retrying a send or claim.

**Export app data** includes settings, credentials, editable skills, memory, and a standalone messaging database snapshot. Keep the ZIP private. Stop the existing connection and background grant before restoring app data.

## User requests

The `requests` MCP source provides `show`, `status`, and `cancel`. It has no
approve or reject operation: a response comes from the user-facing Android UI.
These tools queue an Android `user_request` action with a `user_request` payload.
The bridge advertises `user_requests_supported: true` in its session response.
Only after this negotiation does the phone send the same field on each
authenticated poll. The session request stays unchanged for older bridges.
Missing poll values mean unsupported. This implementation
capability is separate from user consent: Android checks the user's opt-in when
dispatching show; status/cancel remain available to the owner after disabling.
Requests work in Termux-only sessions without granting Android shell, foreground
browser, or cross-app input authority. Withdrawing support cancels unclaimed
requests; claimed work keeps its uncertain receipt until reported or expired.

`show` takes `title` (1–120 Unicode scalars), `message` (1–4000), `kind`
(`message`, `approval`, or `question`), `delivery` (`overlay` by default or `notification`),
and `timeout_seconds` (30–3600, default 300). The whole encoded payload is limited
to 8192 UTF-8 bytes. Unknown fields, explicit bidi overrides/isolates, and control
characters are rejected; message text permits newline and tab. Delivery depends
on the user's opt-in and Android permissions. The receipt reports the actual
delivery, including notification fallback.

Questions accept up to eight `options`, each with a stable `id` and a `label`.
Free-text input remains available with or without options. An omitted or empty
options list produces a text-only question; approvals retain Allow/Deny.

`status` and `cancel` take the opaque `request_id` returned by `show`.
A successful `mcp_result` contains `status: ok`, the matching `op`, and
`value: {request_id, state, delivery}`. States are `pending`, `accepted`,
`rejected`, `acknowledged`, `dismissed`, `cancelled`, `expired`, and `answered`.
An answered question includes `answer` with `option_id`, `text`, or both.
A replay of show returns the original creation receipt, never a new prompt;
status reads the current user response.
The initial show receipt can only be pending; it is not approval. Cancel cannot
return pending or change an already resolved user response. Android scopes
request lookup and cancellation to the owning live session.

Errors use `status: error`, the matching `op`, and `error`:
`disabled`, `not_found`, `notification_denied`, `overlay_denied`, `busy`,
or `invalid_request`. These requests are Control's bounded declarative format,
not a complete A2UI implementation.

## App windows

`ui/windows` lists up to 12 App-control windows as
`window_inventory: {windows: [{window_ref, package_name, display_id, focused}]}`.
It returns no window titles. `ref_continuation` issues the normal private
reference proof. This requires active App control, not just shell/CDP access.

`ui/snapshot` accepts an optional UUID `window_ref` from the latest inventory.
Each connector call has its own MCP owner. Call `windows` with `ref_continuation: true` and retain the initial reply. Pass its `id` as `snapshot_id` and its `ref_proof` to the targeted snapshot. Later `job` receipts do not repeat that proof. For later node actions, also set `ref_continuation: true` on the snapshot and retain its initial proof.

Later calls require the matching `snapshot_id` and `ref_proof` to use that inventory. Omit `window_ref` to keep the existing active-window behavior.
The targeted result contains normal node refs for click, text, Enter and scroll;
it never advertises global Back/Home/Recents. No other operation accepts
`window_ref`. New discovery, dispatch, authorization withdrawal and stale-window
handling retire old references; unknown dispatched actions must not be replayed.

## Local browser apps

Call `skills({"name":"local-apps"})` for the Android app files path, editing instructions, and a working loopback backend example. Create the app directory with Android `exec`. For the entry (`index.html` or `drawing.ui`), optional `title.txt`, and relative assets, pass the resolved absolute destination to the existing file tools. For example, `read({"path":"<APP_FILES_DIR>/apps/greeting/index.html"})` uses automatic routing. Direct MCP file calls also accept explicit `mode` or `ctx`. Automatic `cd` yields a file-only context. For `exec`, a context from explicit-mode `cd` retains its original UID and requires current grants. Open the app from **Home → Apps** in the **Browser / Apps** group.

To remove a file, call `files/delete` through `mcp` with `path` and the current `expected_sha256`. A successful job reports the removed file’s digest in `file_result.sha256`. In QuickJS, pass an absolute `path` and omit `mode` and `ctx` when calling the `read`, `write`, `patch`, or `delete` helper on `tools.files`. Each returns a receipt. Use `await tools.wait(receipt)` to obtain the result.

An optional `start.sh` runs in Termux on explicit opening with Termux permission and native approval. It receives the exact synthetic HTTPS origin without a trailing slash and the decimal port from optional `backend.port` (empty if absent). A web backend binds the declared unprivileged port on `127.0.0.1` and returns the provided origin for browser CORS.

A native form uses the same approved backend. A user submit first checks exact-origin permission with `OPTIONS /action`, then sends URL-encoded fields with `POST /action` and displays the UTF-8 plain-text reply. An `autostart` file containing `boot` includes startup after eligible session recovery in the backend approval. [Entry formats and boot conditions](../../docs/scripting.md#local-browser-apps)

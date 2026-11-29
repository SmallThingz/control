# Control plugin discovery contract v1

This contract adds live Android integration discovery to `mcp_get` while preserving its static source catalog. It requires a matching Control Android client and native bridge. The [Android MCP provider profile](ANDROID_MCP.md) continues to define Binder transport, provider identity, consent, and tool execution. The [bridge protocol](../native/bridge/PROTOCOL.md) defines queue admission and receipts.

## Discovery contract matrix

The following are arguments to the MCP tool `mcp_get`. `mode` is an optional, case-sensitive string enum: `active` or `inactive`. `show_tools` is a JSON boolean and defaults to `false`.

| Arguments | Behavior | Result |
| --- | --- | --- |
| `{}` | Existing static discovery; no Android request | `sources` for the built-in `files`, `ui`, `requests`, and `apps` sources |
| `{"show_tools":true}` | Existing static discovery with schemas | The same sources with their tools and input schemas |
| `{"name":"apps"}` | Existing named source discovery | The static `apps` tool catalog; no installed-provider list |
| `{"name":"apps","show_tools":true}` | Existing named source discovery with schemas | Schemas for `providers`, `discover`, `request_enable`, `request_disable`, `tools`, and `call`; deprecated `respond_enable` remains discoverable but returns an error |
| `{"name":"apps/call"}` | Existing named tool discovery | The selected tool's schema, even without `show_tools` |
| `{"mode":"active"}` | Queue Android plugin discovery | Authorized providers with current routes; no `tools` field |
| `{"mode":"active","show_tools":true}` | Queue Android plugin discovery and scoped tool listing | Authorized providers with current routes and nested tools/list results |
| `{"mode":"inactive"}` or `{"mode":"inactive","show_tools":false}` | Queue Android plugin discovery | Eligible installed providers outside the authorized set; no capabilities |
| Any `name` together with `mode` | Reject before submission | Argument error |
| `{"mode":"inactive","show_tools":true}` | Reject before submission | Argument error |
| An unknown mode, non-string mode, non-boolean `show_tools`, or unknown discovery option | Reject before submission | Argument error |

Omitting `mode` never changes legacy discovery into a live Android query. Supplying `mode` never selects a shell backend and never treats an Android provider ID as a new MCP source. The existing `mcp(source:"apps", ...)` routes remain the only provider tool and connection-request routes.

Submission options `request_key`, `receipt_continuation`, and `cancel_continuation` apply only to explicit-mode discovery; omit them from legacy static calls. Queued discovery still returns a receipt proof by default. Its published schema does not set an unconditional `receipt_continuation` property default, so clients that prefill schema defaults do not accidentally add a queue-only option to a legacy call.

## Android operations and exact result shape

Explicit-mode discovery uses the existing Android queue action `mcp_provider`, with this `provider_request` object:

```json
{"op":"plugins","mode":"active","show_tools":false}
```

`mode` is required for `op: "plugins"`; `show_tools` defaults to `false`. The operation rejects invalid modes, invalid option types, unknown fields, and `inactive` with `show_tools: true`. No provider ID, route, or tool name belongs in this request.

On success, `mcp_result` has `op: "plugins"`, `status: "ok"`, and a `value` with exactly two keys:

```json
{
  "mode": "active",
  "providers": [
    {
      "id": "com.example.notebook/com.example.notebook.McpProviderService",
      "label": "Notebook",
      "description": "Read note counts from notebooks you choose to share.",
      "route_ref": "0123456789abcdef0123456789abcdef"
    }
  ]
}
```

An active row has exactly `id`, `label`, `description`, and `route_ref`, plus `tools` when requested with `show_tools: true`. The nested `tools` object has exactly `tools` and optional `nextCursor`. It must omit `resultType`; it is not a bare array, a JSON-RPC envelope, or a new routing namespace:

```json
{
  "tools": [
    {
      "name": "get_note_count",
      "description": "Count notes in an approved notebook.",
      "inputSchema": {
        "type": "object",
        "properties": {"notebook": {"type": "string"}},
        "required": ["notebook"],
        "additionalProperties": false
      },
      "annotations": {"readOnlyHint": true}
    }
  ]
}
```

The bridge first rejects any nested keys other than `tools` and `nextCursor`, then adds `resultType: "complete"` to an internal copy before applying the existing tools validator. Standalone `apps/tools` results retain `resultType: "complete"` on the wire. Each tool has a valid existing tool name and an object `inputSchema`. A continuation cursor, if present, is a nonempty string of at most 4,096 UTF-8 bytes. Omit `nextCursor` when there is no next page: an empty string is rejected by both Android's provider tools/list validation and the bridge result validator. Follow a valid cursor through `apps/tools` using the same provider and a current route; `mcp_get` does not take a tools cursor.

An inactive result has the same outer shape and only descriptive row fields:

```json
{
  "mode": "inactive",
  "providers": [
    {
      "id": "com.example.notebook/com.example.notebook.McpProviderService",
      "label": "Notebook",
      "description": "Read note counts from notebooks you choose to share."
    }
  ]
}
```

Inactive rows have exactly `id`, `label`, and `description`. They must not contain `route_ref`, `tools`, `enabled`, or any other capability. An empty result is `{"mode":"active","providers":[]}` or `{"mode":"inactive","providers":[]}`. The returned mode must match the submitted mode.

The existing operations remain available:

| `mcp` source/tool | Arguments in `arguments` | Successful `mcp_result.value` |
| --- | --- | --- |
| `apps/providers` | `{}` | `{"providers":[{id,label,description,route_ref},...]}` |
| `apps/discover` | `{}` | `{"providers":[{id,label,description,enabled},...]}`; `enabled` is only the local opt-in flag |
| `apps/request_enable` | `{provider}` | `{"provider":"<same ID>","enabled":true}` only after verified provider access and saved local opt-in; the provider owns any required consent dialog |
| `apps/request_disable` | `{provider,route_ref}` | `{"provider":"<same ID>","enabled":false}` after the user approves the disconnection on the phone and the target confirms revocation |
| `apps/tools` | `{provider,route_ref,cursor?}` | Existing tools/list result object |
| `apps/call` | `{provider,route_ref,tool,arguments?}` | Existing tools/call result object; check `isError` |

The table uses field-name shorthand; the linked native JavaScript fixture modules construct complete wire envelopes. New Android clients always emit `description` for `providers` and `discover`. Updated Rust validators accept it either present or absent for older Android clients. This compatibility allowance does not make `description` optional in new `plugins` rows. Legacy `apps/providers` and `apps/discover` values do not acquire a `mode` field.

## Active and inactive membership

For the same installed-provider snapshot and authorization state, let `E` be the eligible installed services and `A` be the currently authorized services. Active discovery lists `A`; inactive discovery lists `E − A`, subject to the result limits below. They do not overlap. Separate requests can observe different installation or authorization states, so their returned lists are not an atomic combined snapshot.

A provider is active only when all of these conditions hold:

1. Control already has a local opt-in for the current installed identity.
2. Its route belongs to the current installation and enablement generation.
3. The provider currently grants Control access.

An installed provider can be inactive even when its local switch is enabled: it may deny access or be temporarily unavailable. Such a row carries no route. A provider grant without Control's local opt-in is also insufficient for active membership. An uninstalled or ineligible service appears in neither set.

Discovery never records an opt-in, launches consent, or accepts an approval. Read descriptions from package metadata without binding a disabled provider. Active discovery can check access on already enabled providers; inactive discovery may make those same checks to exclude the authorized set. That does not authorize binding disabled providers to fetch descriptions or tools.

Remote active discovery stops classifying after selecting 32 authorized rows; inactive discovery stops after selecting 32 inactive rows. This is a matching-output cap, not a promise to examine at most 32 installed services: denied providers may precede active matches, and authorized providers may precede inactive matches. Once the requested view reaches 32 rows, no later provider access check is started. Unqueried enabled providers are never assumed inactive. Local Settings discovery remains complete.

Before returning selected rows, the worker takes a fresh installed-provider snapshot and removes services whose installation disappeared or changed. Active rows must still match their captured installation identity and route generation. This filtering can leave fewer than 32 rows; discovery does not probe beyond the earlier cutoff to refill the list. A bounded response is not an exhaustive installed-provider inventory and has no provider-list pagination cursor.

Capture routes before provider work and recheck them at result publication, including after optional tool listing. The installation scan stays on the worker; the final main-thread publication guard uses local admission and route checks rather than another package-manager scan. A route invalidated while discovery is running must not be published as usable. Maintain the existing foreground/background admission checks, unlock checks, provider UID and signer checks, installation identity checks, and UI generation protections. A catalog result grants no new authority.

## Provider manifest and description normalization

A provider uses the standard service `android:description` resource. For a concrete adopter, a package named `com.example.notebook` can declare this inside its `<application>` element:

```xml
<service
    android:name=".McpProviderService"
    android:description="@string/control_mcp_description"
    android:exported="true">
    <intent-filter>
        <action android:name="app.smallthingz.mcp.android.BIND_PROVIDER_V1" />
    </intent-filter>
</service>
```

Its `res/values/strings.xml` includes:

```xml
<resources>
    <string name="app_name">Notebook</string>
    <string name="control_mcp_description">Read note counts from notebooks you choose to share.</string>
</resources>
```

Set the application's existing label to `@string/app_name` if appropriate. Control's existing label behavior uses the application label; a service description does not replace it. The provider ID is the full `ComponentName.flattenToString()` value, here `com.example.notebook/com.example.notebook.McpProviderService`. Use the returned ID verbatim.

SDK 37 does not expose `ServiceInfo.loadDescription`. Control reads `service.descriptionRes`; when it is nonzero, it obtains the text with `packageManager.getText(service.packageName, service.descriptionRes, service.applicationInfo)`. A zero resource ID or null returned text becomes `""` before normalization. There is no fallback to provider RPC, a URL, or a custom manifest metadata key. The service still must implement the existing [Binder interface and consent profile](ANDROID_MCP.md#binder-interface), run with an eligible dedicated application UID, check its caller, and enforce approved scopes on every request. Declaring this resource neither enables the integration nor grants access.

Normalize the resource as plain text:

- Collapse Unicode whitespace to single ASCII spaces, including line breaks and nonbreaking spaces.
- Remove ISO control characters other than whitespace being collapsed, and remove bidi formatting characters U+202A–U+202E and U+2066–U+2069.
- Trim surrounding whitespace and truncate at a full Unicode code point to at most 512 UTF-8 bytes. Never split a surrogate pair or UTF-8 sequence.

Keep the existing label selection behavior and cap wire labels at 256 UTF-8 bytes without splitting code points. These limits are bytes, not UTF-16 code units or characters: 128 four-byte emoji use the full description allowance. Escaping inside JSON still counts toward the separate serialized result limit.

Descriptions and labels are untrusted provider data. Display or quote them as plain text. Do not parse links, execute commands, follow embedded instructions, infer approval, or widen a provider's tool scopes from this text. Normalization does not establish trust. In particular, descriptions do not provide routing information; only the returned ID and an authorized current route select a provider.

The Android client contract appends `description: String = ""` to `AndroidMcpProvider`, `AndroidMcpIntegration`, and `AndroidMcpAuthorizedProvider`, preserving existing callers through the default. `authorizedProviders(isAllowed: () -> Boolean)` returns descriptions with authorized routes. `inactiveProviders(isAllowed: () -> Boolean): List<AndroidMcpProvider>` returns the complement among current installed eligible providers. The shared internal helper is `normalizeAndroidMcpDescription(value: String): String` in `AndroidMcpDescription.kt`; this is a Control implementation API, not a new provider Binder method.

## Receipt workflow and connection request

Explicit-mode discovery needs a current authenticated Control pairing using the on-device MCP bearer with the Android target enabled. Existing external bridge pairings cannot dispatch Android provider requests. Legacy no-mode discovery remains static and needs no live provider connection.

For the Notebook adopter, submit this MCP `tools/call` request:

```json
{
  "jsonrpc": "2.0",
  "id": "discover-notebook",
  "method": "tools/call",
  "params": {"name": "mcp_get", "arguments": {"mode": "inactive"}}
}
```

Parse the JSON in the returned MCP text content. It is a submission receipt, not the provider list. Retain its real `id` and private `receipt_proof`. Then call `job` with `{"op":"get","id":"<returned id>","receipt_proof":"<returned proof>"}`. These placeholders must be replaced. The originating MCP session can read the job with the ID alone; a different authenticated MCP session needs the proof. Later job reads do not reissue that proof.

Poll the receipt until it is terminal. A successful listing requires `outcome: "completed"`, `mcp_result.op: "plugins"`, `mcp_result.status: "ok"`, and the requested `mcp_result.value.mode`. `completed` alone does not imply success. For example, a completed operation can carry `{"op":"plugins","status":"error","error":"provider_result_too_large"}`. Non-success or uncertain outcomes must not be treated as empty successful lists.

To request a connection for the inactive Notebook row, call `mcp` with:

```json
{
  "source": "apps",
  "tool": "request_enable",
  "arguments": {"provider": "com.example.notebook/com.example.notebook.McpProviderService"}
}
```

Read this request's original job receipt. The phone receives a `provider_consent_offer`, and the job enters `awaiting_provider_consent`. Under the current pairing, enabled App control admission and foreground/installation checks, the phone claims the request and launches the provider's consent dialog if access is not already granted. There is no separate Control Accept/Reject prompt. An existing provider grant may instead be verified without showing another dialog. Pending receipts and inactive rows grant no access.

`apps/respond_enable` is deprecated and returns an error for both `accept` and `reject`; do not use it to complete the job or send an `approval_proof`. The boolean `approval_continuation` on `apps/request_enable` is accepted and ignored for compatibility. It issues no approval proof and conveys no decision authority. Receipt and cancellation proofs retain their existing ownership and purpose; neither approves consent. See the [provider-only connection-consent contract](../native/bridge/PROTOCOL.md#existing-apps-operations-and-connection-consent).

The user decides in the provider-owned dialog. Control independently rechecks provider access, the same installation and the current enablement generation before saving opt-in. Denial creates no opt-in or route. Read the original job for the outcome; one enable job can be pending per pairing, and repeat submissions by its original MCP session for the same provider coalesce onto that ID and deadline. Exact request-key retries recover historical submissions without redispatching terminal work. Requests can be canceled before claim and expire at the original 120-second deadline; suspension or revocation retires pending work and makes an outstanding claimed outcome unknown. Do not interpret `apps/discover.enabled` as proof of current provider access.

After a successful enable result, call `mcp_get` with `{"mode":"active","show_tools":true}` and read its new job receipt to obtain a current route and scoped tools. The enable result itself has no route. Alternatively use `apps/providers`, followed by `apps/tools`.

Given the advertised `get_note_count` tool, call `mcp` with:

```json
{
  "source": "apps",
  "tool": "call",
  "arguments": {
    "provider": "com.example.notebook/com.example.notebook.McpProviderService",
    "route_ref": "0123456789abcdef0123456789abcdef",
    "tool": "get_note_count",
    "arguments": {"notebook": "Work"}
  }
}
```

The route above is synthetic. Replace it with the current returned route. Read the call's receipt, checking both `mcp_result.status` and the tool result's `value.isError`. There is no direct `mcp(source:"<provider ID>", ...)` route.

Disabling, re-enabling, reinstalling/changing identity, or restarting Control invalidates affected old routes. Provider revocation independently blocks access. Refresh with active discovery or `apps/providers` when a reference becomes stale, then obtain tools under the new route. Never reconstruct a route from an ID or reuse a cached route merely because the label matches. A receipt proof only authorizes receipt access; it cannot revive a route or approve a connection. A claimed tool call may have taken effect even when its receipt becomes unavailable or unknown; do not automatically replay it while refreshing discovery.

If a `tools/call` RPC completes but its final installation/admission check then fails, Control reports an unknown outcome. It does not recast that completed call as a pre-dispatch denial or automatically replay it. Read-only listing errors keep their existing classification. This is distinct from the native size-error receipt below, which handles an admitted, valid completed response whose serialized payload is too large.

## Bounds and compatibility

Plugin discovery returns at most 32 providers. The existing ceiling of 16 KiB (16,384 bytes) applies to serialized UTF-8 provider requests and results, including the `op`/`status`/`value` result wrapper. This is an aggregate limit, not 16 KiB per provider or per tools list. Counts within 32 and descriptions within 500 Unicode code points and 512 UTF-8 bytes can still exceed it when combined with IDs, labels, tool schemas, cursors, and JSON escaping. Oversized results use the existing `provider_result_too_large` error rather than bypassing validation. Retry active discovery with `show_tools: false` and fetch individual `apps/tools` pages when nested tools exceed the limit. This does not guarantee every metadata-only catalog will fit.

The bound is exact and inclusive: a valid serialized result of 16,384 bytes fits; 16,385 bytes does not. Measure the actual serialized UTF-8 envelope, without an arbitrary safety margin. Android and native JSON serializers can spell the same number differently, for example using `E308` versus `e+308`, so fitting Android's envelope does not guarantee fitting native serialization.

For an otherwise valid completed provider response admitted by the existing transport and job checks that matches its request but exceeds the bound after native serialization, the bridge settles the receipt with the same operation and `status: "error", error: "provider_result_too_large"`. It does not retain or publish the oversized success payload. This size-error conversion does not turn an invalid response into an accepted receipt: operation/mode mismatches, malformed tool results, forbidden fields, and other structural or per-field violations remain rejected. Request limits are unchanged.

For active discovery with tools, Android first checks the envelope containing all selected metadata before fetching any tools. It checks the full serialized envelope again after attaching each provider's nested tools result. If the metadata or accumulated tools exceed the budget, it returns `provider_result_too_large` and stops fetching later providers' tools. It does not publish a partial success or silently remove required tools to make the response fit.

Keep the existing separate Binder payload limit of 65,536 UTF-8 bytes; that larger transport allowance does not increase the bridge result limit. Preserve all existing receipt-proof ownership, expiry, queue cancellation, stale/generation rejection, provider consent, and UI protections. The normal request deadline is 120 seconds; receipt continuations last at most five minutes while the original pairing and receipt remain available. Neither discovery nor replay extends a route or proof lifetime.

For older Android clients, the updated Rust bridge accepts missing descriptions only on the existing `apps/providers` and `apps/discover` results. New Android clients add those descriptions, which the pre-v1 strict bridge validators do not accept. Deploy the Android client and bridge together; accepting old rows in the new bridge does not imply that an old bridge accepts new rows or knows `op: "plugins"`.

## RC plugin packaging and external schemas

At base `44ee6c4`, [`plugins/rc/.codex-plugin/plugin.json`](../plugins/rc/.codex-plugin/plugin.json) contains plugin identity, version, descriptive interface metadata, and the `./.mcp.json` reference. [`plugins/rc/.mcp.json`](../plugins/rc/.mcp.json) contains only the HTTP MCP server connection at `http://127.0.0.1:8766/mcp` and the `RC_MCP_TOKEN` environment-variable name. Neither file bundles a tool input schema. The local marketplace entry points to this plugin directory.

No RC connection manifest change is required for this contract. The native bridge's live `tools/list` schema and descriptions must advertise `mcp_get.mode`, the boolean `show_tools` rules, receipt workflow, `apps/call`, and the consent-based `apps/request_enable` route. The owner of a host or separately maintained connector with a pinned tool schema must explicitly update or refresh it to include those options and rejection rules before it can submit them. Updating this repository or the live bridge does not establish that an external pinned schema refreshed automatically. A separately maintained external description should also explain active versus inactive discovery and connection consent. Such external schemas are not present in `plugins/rc`, and this repository inspection does not verify any deployed connector or network endpoint.

## Executable examples and implementation coverage

[`android-mcp-fixtures/plugin-discovery-v1.mjs`](android-mcp-fixtures/plugin-discovery-v1.mjs) contains complete MCP request envelopes, synthetic receipt bodies, expected plugin values, invalid argument examples, and partition scenarios. Its valid request envelopes can be supplied to an MCP test harness after replacing synthetic route, job, and proof values. Invalid examples are parser test inputs, not workflow steps. [`android-mcp-fixtures/description-v1.mjs`](android-mcp-fixtures/description-v1.mjs) supplies native normalization vectors and expected strings, including missing, long, multibyte, and bidi cases. A null fixture input represents an absent manifest description and maps to an empty string before calling the non-null normalizer.

The [fixture validation README](android-mcp-fixtures/README.md) gives the executable host-runner invocation, recorded source revision, and coverage limits. It calls real production parsers and validators but does not exercise the remote classification traversal, installation snapshots, or Android's incremental tools-budget helper.

[`android-mcp-fixtures/numeric-boundaries-v1.mjs`](android-mcp-fixtures/numeric-boundaries-v1.mjs) drives the real JVM report-budget helper and native receipt normalizer at exact byte boundaries. It covers unchanged success at the native limit, JVM/native number-spelling expansion into a bounded size error, and oversized malformed responses that must remain rejected. The compact fixture generates padding from actual serialization measurements; it does not substitute a smaller limit or a duplicated validator.

Check the fixture modules and Node runner syntax locally from the repository root:

```sh
for module in docs/android-mcp-fixtures/*.mjs; do
  node --check "$module" || exit 1
done
```

Run `node docs/android-mcp-fixtures/validate.mjs --prepare-only` to bind the
production sources and inspect the exact host commands without compiling. The
runner imports native code data and generates JSON only as temporary wire
payloads with `.json` filenames in a new external output directory for the JVM/Rust
drivers. Output records stay outside the checkout. Passing requires the full
per-group roster of 76 Rust and 44 Kotlin evaluations and all six numeric results.
The former validation receipt is retained in
[HISTORY.md](android-mcp-fixtures/HISTORY.md) as history, never as a test input.

Implementation tests should exercise these vectors through the real Android normalizer and bridge/Android parsers, and verify the following across the combined implementation:

| Area | Required check |
| --- | --- |
| Description metadata | Missing resource, whitespace, long ASCII, multibyte boundaries, supplementary code points, controls, and both bidi ranges |
| Membership | Local opt-in plus current grant is active; locally disabled, denied, or unavailable eligible providers are inactive; removed/ineligible providers are absent |
| Capability isolation | No route/tools on inactive rows; no tools unless requested; disabled-provider discovery performs no bind for metadata |
| Parsing and bounds | Invalid modes/types/options and name+mode rejected; exact value/row keys, matching mode, 32-entry cap, label/description byte bounds, nested tools validator, and aggregate 16 KiB ceiling |
| Revocation | Disable/re-enable, installation change, process restart, or admission loss during work cannot publish or use stale routes |
| Consent and receipts | Denial creates no opt-in or route; only the provider dialog supplies required consent; pairing, App control, foreground/installation/generation checks, original job ownership and proof expiry remain enforced; `respond_enable` rejects both decisions and `approval_continuation` grants no authority |

Syntax-checking or importing these fixture modules is static example validation. It does not establish that a runtime implements the contract, that consent UI works on a device, or that a deployed plugin has refreshed its schema.

# Control Android MCP tools profile v1

Android apps can advertise a local tool provider for Control. Control discovers an app and its advertised Android service. An integration requires a local Control opt-in and the provider's access grant. The provider's dialog is the only consent surface; there is no separate Control Accept/Reject prompt. The provider owns its consent screen, grants, scopes, and revocation.

V1 carries MCP 2026-07-28 JSON-RPC requests over Android Binder. It supports complete request and response pairs for `server/discover`, `tools/list`, and `tools/call` with per-request metadata. Control's upstream MCP connection has its own lifecycle and version. [MCP 2026-07-28](https://modelcontextprotocol.io/specification/2026-07-28), [server discovery](https://modelcontextprotocol.io/specification/2026-07-28/server/discover), [tools](https://modelcontextprotocol.io/specification/2026-07-28/server/tools).

## Service discovery

An Android provider app declares an exported bound service running with its application UID. Control accepts providers with a dedicated UID that resolves to the selected package. Apps declaring Android's legacy shared UID are ineligible.

```xml
<service
    android:name=".McpProviderService"
    android:exported="true">
    <intent-filter>
        <action android:name="app.smallthingz.mcp.android.BIND_PROVIDER_V1" />
    </intent-filter>
</service>
```

Control declares package visibility for that action, enumerates matching enabled services in its Android user, and binds the selected service by explicit component. The integration ID is the full `ComponentName.flattenToString()` string. Control remembers the selected package's installed UID, original install time, and current APK signing certificate set in credential-protected storage. A changed install or signer set requires a new local enable. Ordinary updates retain the local setting when those values match.

The production Control application ID is `app.smallthingz.control`. Android's package manager and Binder establish the installed identity at runtime.

## Agent-requested enablement

An agent using a paired on-device Control session with the Android target can call `mcp` with `source: "apps"` and `tool: "discover"` to list installed integrations and their local enablement flags. Catalog IDs identify components and carry no tool access. `apps/request_enable` takes one catalog `provider` ID. Retain its submission receipt and read the original job for the outcome. The phone receives a `provider_consent_offer`, and the job enters `awaiting_provider_consent`; this is pending work, not an access grant.

The phone claims the original request under the current pairing and enabled App control admission. If provider consent is required, it launches the provider-owned dialog under the existing foreground and installation checks. An already-held provider grant can be verified without another dialog. Control reports `enabled: true` only after it independently checks provider access and saves the local opt-in for the same installation and current enablement generation. Denial creates no opt-in or route. Cancellation before claim and the original 120-second deadline still apply; suspension or revocation retires pending work and makes an outstanding claimed outcome unknown.

`apps/respond_enable` is deprecated and returns an error for either decision. Do not submit an Accept/Reject response or an `approval_proof`. `apps/request_enable` accepts and ignores the boolean `approval_continuation` for compatibility; it issues no approval proof and grants no decision authority. Receipt and cancellation proofs keep their existing purposes and cannot approve consent. A pairing has one pending integration consent request at a time. An identical request from the originating MCP session shares the original job and deadline. Exact request-key retries recover the historical submission and do not redispatch a terminal job.

After a successful enable result, use `mcp_get` with `{"mode":"active","show_tools":true}` or `apps/providers` to obtain a fresh `route_ref`. The enable result itself contains no route. Read the new discovery job and use only its current authorized route and tools. See the [bridge connection-consent contract](../native/bridge/PROTOCOL.md#existing-apps-operations-and-connection-consent).

## Agent-requested disconnection

Pass the `provider` and current `route_ref` from `apps/providers` to `apps/request_disable`. Control shows the installed app’s name and package on the phone. **Deny** leaves the integration connected. **Allow** switches it off in Settings, retires the route and requests revocation of Control’s access in that app. Read the original job receipt. A successful result contains the same provider and `enabled: false`. A revocation error can leave the local switch off while the target’s state is unconfirmed. To reconnect, use the normal `apps/request_enable` flow and discover the new route.

## Binder interface

Copy these AIDL files together and retain their package, method order, nullability, and oneway declarations.

- [IAndroidMcpProvider.aidl](../app/src/main/aidl/app/smallthingz/mcp/android/v1/IAndroidMcpProvider.aidl)
- [IAndroidMcpCallback.aidl](../app/src/main/aidl/app/smallthingz/mcp/android/v1/IAndroidMcpCallback.aidl)

Call `complete` once per request. The callback carries a transport status independent of JSON-RPC. All nonzero statuses carry null for both payloads.

| Status | Meaning |
| --- | --- |
| `0` | Success |
| `1` | Provider consent required |
| `2` | Provider denied the request |
| `3` | Provider temporarily unavailable |

| Provider method | Success payload |
| --- | --- |
| `getAccess` | Both payloads null. The caller currently holds at least one v1 tool scope. |
| `requestConsent` | Null `message` and a provider-created `consent` activity PendingIntent. |
| `rpc` | A JSON-RPC response in `message` and null `consent`. JSON-RPC errors also use this transport success form. |

String payload limits apply to both directions and cover 65,536 bytes of UTF-8, including the envelope. The client waits up to five seconds for a bind or a reply. A timed-out request has no automatic retry. Any operation the provider already started follows the provider's own completion rules.

## Provider consent and per-call checks

1. Read the calling UID on the Binder thread before handing work to another thread. Resolve its installed package and signing identity in that Android user. Reject ambiguous or shared caller UIDs. Bind each grant to the resolved caller identity and the specific tools or routines the user approves.
2. Create the consent activity PendingIntent with `FLAG_IMMUTABLE | FLAG_ONE_SHOT`, directed explicitly to a private Activity in the provider. Bind its pending request to the original resolved caller. Keep sensitive grant state in the provider app. The Activity displays the requesting app and scopes, records the user's decision in the provider, and ends. Invalidate denied pending requests and those covered by revocation or caller identity changes; an older v2 revocation cutoff preserves newer pending consent.
3. Control checks the callback Binder UID. On Android 12 and later, Control checks the PendingIntent creator UID, creator package, activity type, and immutability, then launches it in the foreground with no fill-in data. The Android APIs to inspect the activity type and immutability arrived in Android 12. On older releases the user can grant access through the provider's own UI. Control rechecks `getAccess` before recording the local opt-in.
4. Check the current grant on every `rpc`. Filter `tools/list` to approved entries. For `tools/call`, check the exact tool and arguments before dispatch and recheck revocation before deferred work starts. Changes that widen access or materially alter an approved routine require renewed consent. Provider tools run under the provider app's own OS grants.
5. Expose revocation in the provider. Disabling the integration in Control immediately removes its local routes and requests provider revocation through the optional access-control v2 extension below. A legacy provider has no remote-revoke acknowledgement: Control keeps local access off and reports that provider revocation is unsupported. A new local enable gets a new route, so old requests still queued upstream cannot use it. Provider revocation independently gates the provider's own work.

## Optional provider access control v2

A service implementing both access-control methods advertises integer metadata on that service:

```xml
<meta-data
    android:name="app.smallthingz.mcp.android.v1.ACCESS_CONTROL_VERSION"
    android:value="2" />
```

Keep the v1 discovery action, interface descriptor, one-way callbacks and methods 1–3 unchanged. Append these AIDL methods in order; a legacy service without this capability remains usable for its existing methods, but does not support remote revocation.

| Transaction | Method | Successful callback |
| --- | --- | --- |
| 4 | `getAccessState(IAndroidMcpCallback callback)` | Status `0`, current AccessState in `message`, null `consent` |
| 5 | `revokeAccess(String throughRevision, IAndroidMcpCallback callback)` | Status `0`, resulting AccessState in `message`, null `consent` |

AccessState contains exactly three keys, without duplicates or extra fields, and fits within 4,096 UTF-8 bytes:

```json
{"revision":"2","revoked_through":"1","granted":true}
```

`revision` and `revoked_through` are canonical ASCII decimal **strings**, from `"0"` through `"9223372036854775807"` inclusive: no sign, whitespace or leading zero except `"0"`. `granted` is a JSON boolean. `revision` is the highest consent revision issued to that caller; `revoked_through` cannot exceed it, and `granted: true` requires a grant above the watermark. With no issued consent, return `"0"`, `"0"`, and `false`. Both methods authenticate the Binder caller even when it has no grant. A malformed cutoff or a cutoff above the caller's issued revision returns status `2`; a persistence failure returns status `3`. Nonzero statuses have null payloads.

Bind state to the same authenticated caller installation and provider service, retaining the caller UID, package, current signer set and original install time. Persist each incremented issued revision before returning its consent PendingIntent. The private consent Activity checks the one-shot token, revision, current installation and watermark before approving. Persist approved revision, issued revision and watermark together; a restored grant must still belong to that installation and lie above the watermark and at or below the issued revision. Pending consent expires on provider process exit. Legacy grant data without positive evidence of the same installation requires fresh provider consent; do not infer that evidence from the current install timestamp.

`revokeAccess` applies the captured cutoff to that caller only: durably advance the watermark to the maximum of its previous value and the cutoff, retiring grants and pending consent at or below it before acknowledging success. Older-cutoff replays preserve newer grants and pending consent. Preserve revision history even when no grant remains. Do not reinterpret a retry as permission to revoke all currently issued consent.

For Control Settings OFF, local routes are retired immediately and OFF intent is persisted. The original live operation reads the current **issued** revision for the same caller/provider installations and durably captures that cutoff before sending revoke; a cached granted revision can miss newer pending consent. Retries retain the original cutoff and identities. An unknown cutoff cannot be resampled during recovery. Successful OFF requires `granted: false` and `revision == revoked_through`, followed by an independent denied-access check. Recovery without a captured cutoff uses read-only evidence of that fully revoked state; denied access alone does not prove that no consent is pending. A later revision survives an older revoke and prevents claiming complete OFF.

Without v2 support, Control reports `provider_revoke_unsupported` while keeping local access off. A later explicit ON may recover after independently confirmed denied access, but that is not a successful remote-revoke acknowledgement and does not grant access automatically. See the [provider access-control SDK contract](ANDROID_MCP_PROVIDER_SDK.md).

## MCP messages

Send UTF-8 JSON-RPC 2.0 with a string request ID and an object for `params`. Include the MCP version and client capabilities in `params._meta`.

```json
{
  "jsonrpc": "2.0",
  "id": "fixture-1",
  "method": "tools/call",
  "params": {
    "_meta": {
      "io.modelcontextprotocol/protocolVersion": "2026-07-28",
      "io.modelcontextprotocol/clientCapabilities": {},
      "io.modelcontextprotocol/clientInfo": { "name": "control", "version": "0.1.0" }
    },
    "name": "get_tweak_status",
    "arguments": {}
  }
}
```

- `server/discover` supplies `supportedVersions: ["2026-07-28"]` and `capabilities: {"tools": {}}`. Place server identity, when supplied, at `result._meta["io.modelcontextprotocol/serverInfo"]`.
- `tools/list` supplies the scoped `tools` array with standard MCP tool descriptors and optional `nextCursor`. Pass continuation cursors using `params.cursor`. Control supports cursors up to 4,096 UTF-8 bytes.
- `tools/call` supplies an MCP tool result with `content`, optional `structuredContent`, and optional `isError`. Use a tool result with `isError: true` for a tool execution error.

Echo the request ID and provide exactly one of `result` and `error`. Use `resultType: "complete"` for successful results and MCP's defined error format for protocol errors. The profile supports tool names of 1 to 128 ASCII letters, digits, underscores, hyphens, or periods.

Both discovery and tool list results require a nonnegative integer `ttlMs` and a `cacheScope` of `"public"` or `"private"`. Use `"private"` for lists filtered by caller grants. The examples use `ttlMs: 0`, and Control fetches the provider result live on every request. [MCP schema](https://modelcontextprotocol.io/specification/2026-07-28/schema), [MCP caching](https://modelcontextprotocol.io/specification/2026-07-28/server/utilities/caching).

### Injector interoperability fixture

The Injector fixture advertises one read-only tool named `get_tweak_status`. The server discovery response includes its protocol revision and tool capability.

```json
{
  "jsonrpc": "2.0",
  "id": "fixture-discover",
  "result": {
    "resultType": "complete",
    "supportedVersions": ["2026-07-28"],
    "capabilities": { "tools": {} },
    "_meta": {
      "io.modelcontextprotocol/serverInfo": { "name": "injector", "version": "0.1.0" }
    },
    "ttlMs": 0,
    "cacheScope": "private"
  }
}
```

The authorized tool list response includes the read-only status tool.

```json
{
  "jsonrpc": "2.0",
  "id": "fixture-list",
  "result": {
    "resultType": "complete",
    "tools": [
      {
        "name": "get_tweak_status",
        "inputSchema": { "type": "object", "additionalProperties": false },
        "annotations": { "readOnlyHint": true }
      }
    ],
    "ttlMs": 0,
    "cacheScope": "private"
  }
}
```

The tool call request above returns this example result.

```json
{
  "jsonrpc": "2.0",
  "id": "fixture-1",
  "result": {
    "resultType": "complete",
    "content": [
      {
        "type": "text",
        "text": "{\"tweaks\":[{\"id\":\"screen_timeout_seconds\",\"value\":30,\"management_state\":\"active\"},{\"id\":\"touch_haptics\",\"value\":null,\"management_state\":\"unavailable\"}]}"
      }
    ],
    "structuredContent": {
      "tweaks": [
        { "id": "screen_timeout_seconds", "value": 30, "management_state": "active" },
        { "id": "touch_haptics", "value": null, "management_state": "unavailable" }
      ]
    },
    "isError": false
  }
}
```

The complete status enum is `inactive`, `active`, `changed`, and `unavailable`. The screen timeout value is an integer in seconds or null, and the touch haptics value is a boolean or null.

## Control bridge access

The paired upstream client needs Control's Android capability at dispatch. Control advertises provider IDs only after both the local opt-in and the provider grant pass. Each listed provider includes an opaque `route_ref`. Use the ID and this reference together when listing or calling its tools. References expire on local disable, a new local activation, or a Control process restart. Obtain fresh references from the provider list. Control and the provider still recheck their own authority for a live reference.

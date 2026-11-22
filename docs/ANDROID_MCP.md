# Control Android MCP tools profile v1

Android apps can advertise a local tool provider for Control. Control discovers an app and its advertised Android service. An integration requires Control approval and the provider's own access grant. The provider owns its approval screen, grants, scopes, and revocation.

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

An agent using a paired on-device Control session with the Android target can call `mcp` with `source: "apps"` and `tool: "discover"` to list installed integrations and their local enablement flags. Catalog IDs identify components and carry no tool access. `apps/request_enable` takes one catalog `provider` ID and opens a Control approval prompt. In the background, the notification opens Control for review. Requests can be rejected, canceled before acceptance, or expire.

The active MCP session can use `apps/respond_enable` with the approval job ID and an explicit Accept or Reject decision while App control is enabled and that exact prompt is visible. Control applies the same button action shown to the user. A provider that requires its own consent still presents that consent independently. Control reports the integration enabled only after it verifies the provider callback grants access and saves the local opt-in for the same installation. Use `apps/providers` to obtain an active `route_ref` for that authorized provider.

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
2. Create the consent activity PendingIntent with `FLAG_IMMUTABLE | FLAG_ONE_SHOT`, directed explicitly to a private Activity in the provider. Bind its pending request to the original resolved caller. Keep sensitive grant state in the provider app. The Activity displays the requesting app and scopes, records the user's decision in the provider, and ends. Invalidate pending requests on denial, revocation, or caller identity changes.
3. Control checks the callback Binder UID. On Android 12 and later, Control checks the PendingIntent creator UID, creator package, activity type, and immutability, then launches it in the foreground with no fill-in data. The Android APIs to inspect the activity type and immutability arrived in Android 12. On older releases the user can grant access through the provider's own UI. Control rechecks `getAccess` before recording the local opt-in.
4. Check the current grant on every `rpc`. Filter `tools/list` to approved entries. For `tools/call`, check the exact tool and arguments before dispatch and recheck revocation before deferred work starts. Changes that widen access or materially alter an approved routine require renewed consent. Provider tools run under the provider app's own OS grants.
5. Expose revocation in the provider. Disabling the integration in Control immediately removes its local routes. A new local enable gets a new route, so old requests still queued upstream cannot use it. Provider revocation independently gates the provider's own work.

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

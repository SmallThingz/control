# Android MCP provider SDK

Embed this Android library to expose your app's own actions, settings and screens to Control. The SDK supplies the Binder service, consent Activity, caller identity checks, durable grants, revocation and MCP routing. Your app registers explicit handlers. Android permissions and consequential in-app confirmations still belong to the user.

The library and runnable [sample](../samples/mcp-provider) live in this repository. It requires Android API 28+ and Java 17; first-time consent through Control requires Android 12 (API 31) or later. It has no runtime dependency on Control or its UI library. It implements Control's current [access-control v2 contract](../docs/ANDROID_MCP_PROVIDER_SDK.md).

## Add the library

Inside this repository:

```kotlin
dependencies { implementation(project(":android-mcp-provider")) }
```

For another repository, build the AAR and add it as a local library:

```sh
./gradlew :android-mcp-provider:assembleRelease
# android-mcp-provider/build/outputs/aar/android-mcp-provider-release.aar
```

```kotlin
dependencies { implementation(files("libs/android-mcp-provider-release.aar")) }
```

This does not require a separate repository or a published Maven coordinate. Keep the AAR version pinned and rebuild it when adopting SDK changes.

## Register tools

Subclass `McpProviderService` and return a stable collection from `registeredTools()`. The [sample service](../samples/mcp-provider/src/main/java/app/smallthingz/mcp/sample/SampleProviderService.java) shows a complete read, persistent setting update and dialog handler.

```java
public final class MyProvider extends McpProviderService {
    @Override protected Collection<McpTool> registeredTools() {
        return Arrays.asList(
            McpTool.action("get_compact_layout",
                "Read this app's saved compact-layout setting.", "1",
                McpInputs.none(), (call, args) -> McpTool.result(
                    "Current compact-layout setting.", new JSONObject().put("enabled",
                        getSharedPreferences("settings", MODE_PRIVATE)
                            .getBoolean("compact_layout", false)))),
            McpTool.action("set_compact_layout",
                "Change this app's saved compact-layout setting.", "1",
                McpInputs.none().bool("enabled", "Use compact layout."),
                (call, args) -> {
                    boolean enabled = args.bool("enabled");
                    call.requireAccess();
                    boolean saved = getSharedPreferences("settings", MODE_PRIVATE)
                        .edit().putBoolean("compact_layout", enabled).commit();
                    if (!saved) return McpTool.error(
                        "Could not save the setting. Read its current value before retrying.",
                        "save_failed");
                    return McpTool.result("Compact-layout setting saved.",
                        new JSONObject().put("enabled", enabled));
                })
        );
    }
}
```

`McpInputs` builds required boolean, string and signed 64-bit integer arguments. It rejects missing, extra or incorrectly typed fields before invoking the handler. Strings are not silently converted into booleans or numbers. For richer schemas, construct `McpTool` with a standard descriptor and validate every argument in your handler before any effect; throw `McpTool.InvalidArguments` for invalid input.

Register the exported service in your manifest:

```xml
<service
    android:name=".MyProvider"
    android:exported="true"
    android:description="@string/mcp_description">
    <intent-filter>
        <action android:name="app.smallthingz.mcp.android.BIND_PROVIDER_V1" />
    </intent-filter>
    <meta-data
        android:name="app.smallthingz.mcp.android.v1.ACCESS_CONTROL_VERSION"
        android:value="2" />
</service>
```

The AAR contributes a private consent Activity. Keep it unexported and in the same process as the provider service. Use the default app process for both. The action's `V1` suffix is the existing Android Binder discovery name; the advertised access-control contract is v2.

To use your app's own dialog styling, override the consent Activity's `android:theme` in your manifest with the normal manifest-merger `tools:replace="android:theme"` directive. Keep its identity, private visibility and process binding unchanged.

## Settings, actions, screens and dialogs

| Capability | Convention | Result |
| --- | --- | --- |
| Read | `get_settings`, `get_ui_state`, `list_items`; no hidden mutations | Structured current values; distinguish unavailable data from an empty result |
| Saved setting | `set_sort_order({order})`; explicit absolute value | Return the applied value only after saving succeeds |
| Action | `archive_item({id})`; validate before effects | Describe completed work, or explicitly report that work was only queued |
| Screen | `open_settings` | `requested` when queued; `shown` only after the destination is actually presented |
| Dialog | `open_sort_dialog` | `shown` or `already_showing`; preserve unrelated dialogs and their drafts |

Keep tool names stable. Describe the actual scope and required state rather than internal implementation details. Use `structuredContent` for machine-readable values and a short text summary for the agent. `McpTool.error(message, code)` represents an authorized operation that could not complete; use stable, actionable codes such as `foreground_required` or `save_failed`. Unexpected handler exceptions become tool execution errors, not an automatic revocation of the caller.

A tool can expose any operation your app deliberately implements, including its settings and navigation. It does not acquire Android permissions or unrestricted control of other apps. Keep app-specific invariants, human approvals and consequential confirmations in the underlying handlers.

## Main-thread UI operations

Register a concrete Activity and handler with:

```java
McpTool.ui("open_settings", "Open this app's settings.", "1",
    McpInputs.none(), MainActivity.class,
    (activity, call, args) -> {
        activity.openSettings();
        return McpTool.result("Requested settings.",
            new JSONObject().put("state", "requested"));
    });
```

Attach eligible Activities from `onResume` with `McpUi.attach(this)`; detach from `onPause` with `McpUi.detach(this)`. The helper dispatches on Android's main thread only when exactly one eligible Activity is visibly focused and its concrete class matches the registered screen. This also handles multi-window focus changes. Consent windows are never tool targets. Otherwise it returns `foreground_required`, telling the agent to open and focus the required screen.

UI handlers must be quick. Do not block the main thread with network or disk work. For navigation within an Activity, call its existing public navigation methods and preserve drafts/back behavior. For another Activity, follow Android's ordinary foreground navigation rules. The SDK does not work around background Activity-launch restrictions.

A dialog tool must distinguish showing a dialog from the user answering it. Do not report consent based on opening a window. While SDK consent is visible, UI tools return `foreground_required`. Another dialog that takes focus from the Activity can also produce this result before the handler runs; `already_showing` is only available when the handler is admitted. For multi-step app workflows, bind later actions to the current operation or dialog identity, reject stale state, and preserve unrelated modal work.

For an already-open native dialog, expose its app-owned state instead of driving its window controls. For example, `get_sort_draft(operationId)` and `set_draft_order(operationId, order)` can validate the current draft identity, and the dialog can observe that draft while the user keeps the final Apply decision. A worker handler may post a state update to the main thread and recheck `call.requireAccess()` immediately before applying it; report `requested` until it completes. That does not supply the UI helper's focus checks and must not be used as a fallback for driving a window. The sample uses an in-Activity dialog panel, which keeps the same focused window.

## Consent and revocation

Approval identifies the requesting app, this provider and the registered capabilities. Grants bind the Binder UID, package, installation time, current signing certificates, service, tool schemas and scope versions. Changing a schema, scope text or `scopeVersion` requires fresh approval. Increment `scopeVersion` whenever behavior widens without another descriptor change.

The SDK rechecks authorization before execution and before returning a result. Call `call.requireAccess()` immediately before deferred effects or a later commit. A completed revocation prevents subsequent admission; it cannot undo effects that already happened. Do not retain a `McpCall` for indefinite background jobs: calls have a five-second admission deadline.

Control Settings OFF uses the provider's durable revision/watermark protocol. Apps can also revoke locally, off the main thread:

```java
McpProviderService.revoke(context, MyProvider.class, caller);
```

Alternatively, revoke every caller of this service:

```java
McpProviderService.revokeAll(context, MyProvider.class);
```

These methods return after persistence succeeds and throw if it fails. The sample includes a user-facing Revoke access button. Durable grants survive provider process restart. Uncompleted consent requests expire after ten minutes or process death; rotation does not extend the deadline. Request fresh consent after expiry. There can be at most 64 pending offers across the provider process; a new caller/service pair at capacity receives unavailable without advancing its revision. Expiring an offer does not remove an existing approved grant or its revocation history. Back or Deny grants nothing.

## Completion and retries

Each service serializes RPC dispatch on a bounded worker; its idle thread expires. Action handlers run on that worker, and UI handlers run on the main thread. Queue time counts toward the five-second deadline, which is checked again before returning the result. Keep work bounded and release owned resources in `finally`. The SDK does not automatically replay a tool. A timeout, lost reply, or revocation after execution can leave an operation's outcome uncertain. Read the existing operation receipt or current state before retrying a mutation. For long operations, register start/status/cancel tools and return an app-owned operation ID; the app owns cancellation and progress.

In a Control `apps/batch`, earlier successful calls may already have taken effect when a later call fails. Return absolute settings and stable identifiers so the agent can reconcile partial completion. Do not claim transactionality across tools.

Tool catalogs are paginated within Control's receipt limit. Large results should be paged or exported through an explicitly implemented file capability, not placed in oversized JSON strings. The SDK currently provides tool routing, not automatic file storage or streaming; Control's existing file transport remains separate.

## Build and verify

```sh
./gradlew :android-mcp-provider:testDebugUnitTest \
  :android-mcp-provider:assembleRelease :samples:mcp-provider:assembleDebug
```

Install the sample in an ordinary test environment, open it, and enable it in Control Integrations. Approve its SDK-owned consent dialog. Read `get_status`, call `set_show_details` and read it back. With the sample focused, call `open_status_dialog`. Turn access off in Control and verify further calls are denied. Re-enable only with fresh consent; also exercise the sample's Revoke access button.

Local unit and component tests do not by themselves establish installed, cross-app Binder or user-consent acceptance. Keep those results distinct when qualifying an app.

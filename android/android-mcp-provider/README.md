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

For tools used only through a bound service, implement `registeredTools()` on `McpProviderService`. For durable jobs, use one immutable tool catalog for both startup paths. Register your Application class with `android:name=".MyApp"` on the manifest's `<application>` element (or add this initialization to your existing Application). After each process restart, initialize the current catalog before a worker calls `requireJobAccess`, even if the service has yet to bind.

```java
// MyApp.java
public final class MyApp extends Application {
    static List<McpTool> tools;

    @Override public void onCreate() {
        super.onCreate();
        SharedPreferences settings = getSharedPreferences("settings", MODE_PRIVATE);
        tools = Collections.unmodifiableList(Arrays.asList(
            McpTool.action("get_compact_layout",
                "Read this app's saved compact-layout setting.", "1",
                McpInputs.none(), (call, args) -> McpTool.result(
                    "Current compact-layout setting.",
                    new JSONObject().put("enabled", settings.getBoolean("compact_layout", false)))),
            McpTool.action("set_compact_layout",
                "Change this app's saved compact-layout setting.", "1",
                McpInputs.none().bool("enabled", "Use compact layout."),
                (call, args) -> {
                    boolean enabled = args.bool("enabled");
                    call.requireAccess();
                    if (!settings.edit().putBoolean("compact_layout", enabled).commit()) {
                        return McpTool.error("Could not save the setting. Read it before retrying.", "save_failed");
                    }
                    return McpTool.result("Compact-layout setting saved.",
                        new JSONObject().put("enabled", enabled));
                })
        ));
        McpProviderService.initialize(this, MyProvider.class, tools);
    }
}

// MyProvider.java
public final class MyProvider extends McpProviderService {
    @Override protected Collection<McpTool> registeredTools() { return MyApp.tools; }
}
```

The Application keeps these handlers for the life of the process. Capture application-scoped dependencies such as the preferences above. Keep Activity and View instances out of the catalog. A `.ui` handler receives the current Activity when it runs. On creation the service registers the catalog returned by `registeredTools()`. The SDK registry retains only tool names and fingerprints per service and rejects a different catalog within that process. The [sample service](../samples/mcp-provider/src/main/java/app/smallthingz/mcp/sample/SampleProviderService.java) shows a settings read, persistent update and dialog handler.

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

When the user enables the provider in Control, the SDK consent screen identifies the requester, provider and tools. The standard SDK dialog starts with every permission unchecked. The user selects only the tools they want to enable; Allow records exactly those selections in the SDK ledger. Later calls within that grant use the recorded approval. To change the selection, revoke/disconnect and request consent again. Grants bind the caller's UID, package, installation time and current signing certificates to the service and approved tool fingerprints. Changing a tool's schema, scope text or `scopeVersion` requires fresh approval for that tool. Increment `scopeVersion` whenever behavior widens without another descriptor change.

### Account or resource permissions

A provider can additionally require permission for a particular account, folder or other app-owned resource. Override `requiresResourceSelection()` to return true, and `registeredResources()` to return the current resource snapshot. The SDK does not load resource metadata in Service.onCreate; it validates and commits resource consent off the UI thread. Report temporarily unavailable metadata by throwing rather than returning an empty collection, so a failed cold read does not withdraw an existing pending offer. Returning null (the default) means tool-only access; a non-null empty collection means there are no available resources. Use stable opaque ASCII IDs that identify one enrollment, never recycle a removed ID, and increment the scope version whenever resource access changes. Supply readable labels such as the account address, not tokens or secrets. The method must be lightweight, read-only and independent of grant database calls; the SDK also invokes it during admission and consent validation.

```java
@Override protected boolean requiresResourceSelection() { return true; }
@Override protected Collection<McpResourceScope> registeredResources() {
    return List.of(new McpResourceScope("enrollment-id", "Personal account", "1"));
}
// Filter account inventories with call.permitsResource(accountId).
// Recheck immediately before each read, write, and data-bearing result:
call.requireResource(accountId);
```

User consent requires at least one tool and one resource for a resource-scoped provider. Resource approval does not grant another tool; tool approval does not grant another resource. The SDK checks the current caller, grant revision, tool fingerprint and current resource fingerprint. The app must explicitly enforce resource selection for every resource-bearing operation, including lists, cached results and worker effects. Resource-scoped providers cannot capture background-job authorization with the tool-only job API. To migrate an existing broad grant, bump every affected tool scope version and require fresh user approval. Use `McpApproval.resourceNames` (opaque resource IDs, separate from tool `scopeNames`) in connected-app settings; map labels locally without storing credentials in the SDK.

If an agent requests access while Control has an active background connection, Control posts a **Review request** notification when its window is hidden and notifications are enabled. Tapping it brings Control forward. Once unlocked and focused, Control checks the request and opens the provider's own consent Activity using the provider-issued pending intent. The user makes one grant decision there. If alerts are muted, opening Control also resumes review. Consent has no time limit; a withdrawn or superseded request cannot grant access.

Give users one **Connected apps** list in provider settings. If your app already manages connections, integrate the SDK approvals into that screen. Load the immutable approval list off the main thread. Show each recorded installation's `packageName` and approved `scopeNames`. These rows describe recorded approvals, including after restart. The SDK checks the current installation and catalog when admitting work.

```java
List<McpApproval> clients = McpProviderService.approvedClients(context, MyProvider.class);
```

When the user selects Revoke on a row, pass that row's opaque installation key back to the same service off the main thread. Refresh the list after the write succeeds.

```java
McpProviderService.revokeClient(context, MyProvider.class, selected.installationKey);
```

Alternatively, revoke every caller of this service:

```java
McpProviderService.revokeAll(context, MyProvider.class);
```

The sample’s **Connected apps** list shows the package, install time, UID, abbreviated signing ID and approved tools for each recorded installation. **Revoke access** acts on one row. **Revoke all MCP access** applies to the service. The list refreshes on resume and after successful revocation. [Sample approval UI](../samples/mcp-provider/src/main/java/app/smallthingz/mcp/sample/ApprovedClientsView.java).

Revocation returns after persistence succeeds and throws if it fails. Durable grants survive provider process restart. The SDK upgrades its own schema v1, v2 and v3 databases in place to v4, preserving recorded approvals, revocation history, pending consent and existing job references. Existing references retain their legacy null instance binding.

Approved apps form a persistent allowlist for the exact provider service, installed caller identity and approved tools. Approval has no timeout. The SDK checks the package, signing identity and installation on each admission; reinstalling an app or changing a tool does not silently inherit permission.

Unanswered consent requests are stored durably and have no age limit. Reopening the same request after process restart does not require a new grant. A request ends when the user decides, it is withdrawn or revoked, or validation observes a different resolved caller installation or tool catalog. An inconclusive lookup retains the request without approving it. The consent Activity uses the stored request identity; it does not accept a bearer consent token as authorization. There can be at most 64 pending requests; a new caller/service pair at capacity receives unavailable without advancing its revision. Denial and revocation retain the revision history. Back or Deny grants nothing. Ordinary RPC execution deadlines still bound tool calls; they do not expire consent or approved access.

## Authorize a durable job

A job is app-owned work that may run after the original RPC returns or the process restarts. The app owns its job IDs, queue, progress, outputs and cancellation. The SDK stores authorization for the originating tool. Start, status and cancel are ordinary scoped tool calls, each with its own five-second deadline.

| Export tool | Handler contract |
| --- | --- |
| `start_export` | Look up the app’s durable receipt for this caller installation and request ID. On a retry, return the existing job and state. For a new export, durably record an inert job with a service-unique job ID and fresh instance UUID, capture authorization inside the start handler, and persist the receipt and reference before making the job runnable. Return the job ID and `queued` once accepted. |
| `get_export_status` | Check that the job belongs to the authenticated caller installation. Return its recorded state and any completed result. A stable request ID lets the caller find the original job after a lost start reply. |
| `cancel_export` | Check the same ownership and record cancellation. Return `cancel_requested` while the worker is stopping and `cancelled` once it has stopped. |

Call `captureForJob` synchronously on the thread running the admitted handler, before it returns and within the original RPC deadline. A posted callback or a retained `McpCall` cannot capture later. Capture writes SQLite synchronously, so use a worker-backed `.action` for routine job starts. A capture storage failure is reported as provider unavailable. Keep the reference private and return the app job ID and status.

```java
// instanceId is the fresh UUID already committed in the app's inert job record.
String reference = call.captureForJob(jobId, instanceId);
```

An instance ID contains 1 to 256 characters without NUL. Generate and persist a fresh UUID for each job incarnation, including when reusing a logical job ID. The SDK validates the length and characters without requiring UUID format. The instance identifies cleanup, while the SDK-generated opaque reference authorizes worker checks.

While a reference is live, capturing the same service and job ID returns that reference only for the same instance binding, caller installation, approved revision and tool fingerprint. The one-argument `captureForJob(jobId)` overload uses a legacy null binding. A bound instance conflicts with a legacy row or a different instance, and capture preserves the existing binding. After release or pruning of a revoked grant’s reference, a newly authorized capture for that job ID can return a new reference. Use the app’s durable receipt to prevent a retried start from executing the export twice. The SDK allows up to 1,024 live references in total. If a new job fails to enqueue, reconcile its durable state and release its reference once the app knows the job will never run.

On the worker, load the saved ID and reference. Check cancellation and call the following before starting protected work and again immediately before publishing or committing a later effect.

```java
McpProviderService.requireJobAccess(context, MyProvider.class, jobId, reference);
```

Each check reads the current SDK grant, verifies the installed caller, and matches the original approved revision and the tool fingerprint in the initialized catalog. A later approval cannot revive the old job. The worker check has no five-second RPC deadline. Capturing or checking a reference never extends the original RPC. Revocation can race an effect already admitted and cannot roll it back.

If the local job check throws `SecurityException`, stop the stale job. `IllegalArgumentException` indicates a malformed job ID or reference. `IllegalStateException` indicates missing catalog initialization. A `SQLiteException` indicates a storage failure. Keep protected work paused while resolving the failure and recheck before retrying.

On completion, cancellation or terminal failure, clean up app-owned resources and partial output, record the actual outcome, and release the exact reference. Keep the reference until release succeeds so cleanup can retry after restart, even if the caller has lost access.

```java
McpProviderService.releaseJobAccess(context, MyProvider.class, jobId, reference);
```

Release is idempotent. Transient worker retries keep the reference while the job is live.

A process can stop after SDK capture commits and before the app persists the returned reference. On restart, the app can reconcile its pre-recorded inert job using its persisted instance ID. Durably mark the attempt abandoned and serialize all capture and cleanup paths for that instance, including already-admitted handlers. Those paths must check retirement and prevent capture from committing after cleanup. The durable mark alone cannot stop an already-admitted handler.

```java
McpProviderService.releaseAbandonedJobAccess(context, MyProvider.class, jobId, instanceId);
```

This provider-local method deletes only the row matching the service, job ID and expected instance ID. Repeating cleanup or finding a different instance succeeds without deleting that other row. It can run after restart or revocation without catalog initialization. Malformed job or instance IDs throw `IllegalArgumentException`, and storage failures propagate as `SQLiteException` so the app can retry cleanup. Legacy null-bound rows continue to use exact-reference release.

Cleanup provides no permanent fencing. A late or already-in-flight capture for the same instance can recreate its row after cleanup. Keep retired instances retired in the app, and use a fresh persisted instance for each new job incarnation. A replacement with a different instance is protected from cleanup for the old instance in either operation order.

## Run a job's foreground UI effect

Use `McpUi.runJob` from a worker with the job ID and opaque reference already saved by the app. Initialize the service catalog before resuming jobs. The target Activity uses the existing `McpUi.attach` in `onResume` and `McpUi.detach` in `onPause`. Admission requires that exact concrete Activity class to be attached, visible and focused, with no SDK consent window visible.

```java
CancellationSignal cancellation = new CancellationSignal();
McpUi.JobResult result = McpUi.runJob(context, MyProvider.class, jobId, reference,
        MyActivity.class, targetIsCurrent, effect, deadlineElapsedRealtime, cancellation);
```

`targetIsCurrent` is an app-owned, pure in-memory predicate that checks the prepared target and revision. It runs only at final main-thread admission after the SDK refetches current foreground ownership. `effect` performs the bounded UI operation inline on main. The SDK performs its PackageManager checks, SQL validation and cleanup on the worker. Calling `runJob` on main throws `IllegalStateException` before that work. Admission covers this inline callback; later app-owned continuations retain their existing job-authorization obligations.

The method supports admission on API 30 and later. Earlier API levels return `UNSUPPORTED_API` without a fallback or a minimum-SDK change. It uses one absolute `SystemClock.elapsedRealtime()` deadline, capped at five seconds from entry, together with an independent monotonic budget. The budget is never restarted. It bounds normal SQL-contention and UI-wait admission, and does not force a blocked PackageManager, native I/O or thread to terminate. The method retains no `McpCall` and creates or renews no grant.

Pass null for no explicit cancellation, or a fresh, exclusive `CancellationSignal` dedicated to this one attempt. The SDK sets and clears its single listener until the method returns. The caller may call `cancel()`, and must not replace the listener, share the signal with another operation, or reuse it for a later attempt. Pre-claim cancellation or worker interruption prevents effect invocation. The worker's interrupt flag is preserved on return. Cancellation or interruption after claim cannot undo an admitted effect.

| `JobStatus` | Outcome for this attempt |
| --- | --- |
| `NOT_FOCUSED`, `STALE_TARGET` | Current foreground ownership or the target predicate rejected admission. |
| `DENIED` | The job reference, requesting installation, original approval or current tool scope was rejected. |
| `BUSY` | The single writer-acquisition attempt encountered contention. The SDK does not retry with an old identity snapshot. |
| `TIMEOUT_BEFORE_CLAIM`, `CANCELLED_BEFORE_CLAIM` | The attempt retired before admission. |
| `UNAVAILABLE_BEFORE_CLAIM`, `UNSUPPORTED_API` | Preparation failed or the platform does not support admission. |
| `EFFECT_RETURNED` | The callback returned normally and was observed within the fixed budget, with successful lease cleanup. |
| `CLAIMED_EFFECT_UNCERTAIN` | Admission occurred, but callback failure, late or unobserved completion, interruption, cancellation or cleanup failure left the outcome uncertain. |

For pre-claim outcomes, `JobResult.status` retains the first decision. `cause` is an optional diagnostic and may be null even for an uncertain outcome. `wasClaimed()` is true only for `EFFECT_RETURNED` and `CLAIMED_EFFECT_UNCERTAIN`. False means the SDK never invoked this attempt's effect callback. App receipts and stable operation identity govern cross-attempt deduplication and establish durable completion. Record and reconcile the app's actual outcome before retrying an uncertain effect. The SDK never automatically replays it.

The final main-thread claim is the admission point for the original job approval. Ledger validation and that claim are ordered against SDK ledger writers, and a later approval cannot revive an old job reference. An effect already admitted at claim cannot be rolled back by later revocation. Requesting-app installation is checked at fresh worker preflight. SQLite does not fence OS installation changes at claim.

## Completion and retries

Each service serializes RPC dispatch on a bounded worker; its idle thread expires. Action handlers run on that worker, and UI handlers run on the main thread. Queue time counts toward the five-second deadline, which is checked again before returning the result. Keep work bounded and release owned resources in `finally`. The SDK does not automatically replay a tool. A timeout, lost reply, or revocation after execution can leave an operation's outcome uncertain. Read the existing operation receipt or current state before retrying a mutation.

In a Control `apps/batch`, earlier successful calls may already have taken effect when a later call fails. Return absolute settings and stable identifiers so the agent can reconcile partial completion. Do not claim transactionality across tools.

Tool catalogs are paginated within Control's receipt limit. Large results should be paged or exported through an explicitly implemented file capability, not placed in oversized JSON strings. The SDK currently provides tool routing, not automatic file storage or streaming; Control's existing file transport remains separate.

## Build and verify

```sh
./gradlew :android-mcp-provider:testDebugUnitTest \
  :android-mcp-provider:assembleRelease :samples:mcp-provider:assembleDebug
```

Install the sample in an ordinary test environment, open it, and enable it in Control Integrations. Approve its SDK-owned consent dialog. Read `get_status`, call `set_show_details` and read it back. With the sample focused, call `open_status_dialog` and dismiss it. In **Connected apps**, find Control and tap its **Revoke access** button. Verify the row disappears after refresh and further calls are denied. Re-enable with fresh consent, then turn access off in Control to exercise revocation from the client.

Local unit and component tests do not by themselves establish installed, cross-app Binder or user-consent acceptance. Keep those results distinct when qualifying an app.

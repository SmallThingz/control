# Android MCP provider access control v2

For new integrations, use the [Android MCP provider library and sample](../android-mcp-provider/README.md). It implements this contract and supplies typed tool registration, consent, durable grants, revocation and foreground UI dispatch. The following is the wire contract for interoperability.

Integration enablement uses the provider's consent screen. The provider owns the grant and uses the Android Binder caller's authenticated installation identity on every call. A grant belongs to that caller and the specific provider service.

## Capability and Binder contract

Advertise integer service metadata `app.smallthingz.mcp.android.v1.ACCESS_CONTROL_VERSION` with value `2` on each provider service. Control requires both methods below. Keep the `app.smallthingz.mcp.android.BIND_PROVIDER_V1` action, the existing interface descriptor and methods 1–3, and the existing one-way callback. Append these methods in order.

| Method | Transaction | Successful callback |
| --- | --- | --- |
| `getAccessState(IAndroidMcpCallback callback)` | 4 | Status `0`, AccessState in `message`, null `consent` |
| `revokeAccess(String throughRevision, IAndroidMcpCallback callback)` | 5 | Status `0`, resulting AccessState in `message`, null `consent` |

An AccessState message contains exactly the following fields.

```json
{"revision":"2","revoked_through":"1","granted":true}
```

Both revisions are canonical ASCII decimal strings in the inclusive range `0` to `9223372036854775807`. Zero is `"0"`. The watermark `revoked_through` never exceeds `revision`, the highest consent revision issued to this caller by this service. An authenticated caller with no issued revisions gets both values at zero and `granted: false`. A malformed cutoff or one above the caller's highest issued revision is denied with status `2`. Nonzero statuses carry null payloads. A persistence failure is unavailable with status `3`.

## Issuance, consent, and revocation

- For a new or changed consent request, increment and persist the caller's revision before returning its PendingIntent. Reissuing an identical unanswered request reuses the existing revision. The private Activity receives a reusable immutable intent identifying the exact service, caller installation and revision, then checks the durable request and current tool catalog before applying the user's decision. Allow requires a matching pending revision above the current watermark. Replacing or withdrawing that request invalidates the earlier revision.
- A grant authorizes `getAccess` and scoped RPCs only while its revision exceeds the caller's watermark. The original consent, access and RPC status and payload conventions continue to apply.
- Authenticated callers may revoke their own grant or pending consent even when they currently lack a grant. Persist the maximum of the existing watermark and the supplied cutoff, clear that caller's grant and pending request at or below the watermark, and return its resulting AccessState. Handle replays idempotently. Newer grants and pending requests survive older revocations. Other callers and services keep their own state.
- Persist the approved grant revision alongside the exact caller installation, issued revision and watermark. After a provider process restart, that caller retains access if the restored grant revision exceeds the watermark and is at most the issued revision. Pending consent is durable and has no timeout; approval is tied to the stored request, current installation and tool catalog rather than a temporary consent token.

## Provider-local approvals and jobs

The SDK ledger is the authority for consent. The provider's settings can read an immutable snapshot with `approvedClients(context, serviceClass)` and revoke a selected installation with `revokeClient(context, serviceClass, installationKey)`. Use the key returned in the approval row. Scope names in that row describe the recorded approval. Admission separately checks the current tool fingerprint and installed caller.

A long-running app job starts through a normal scoped `tools/call`. Within that call's five-second deadline, the running handler calls `captureForJob(jobId)` synchronously on its own thread. This records the original authorization and returns a private opaque reference. A SQLite failure during capture is reported as provider unavailable. The app persists the reference with the job. Schema v2 adds a job-reference table to the SDK’s own SQLite database, with a total limit of 1,024 live references. Opening an existing SDK schema v1 database preserves its caller and service identities, issued and approved revisions, revocation watermarks, and scope fingerprints. A repeat capture for the same service and job ID returns the existing reference only while it is live and the caller installation, grant revision and tool fingerprint match. Release or pruning after revocation allows a newly authorized capture to issue a new reference. The app’s durable receipt governs retries of the underlying operation.

On process startup, `McpProviderService.initialize(context, serviceClass, catalog)` supplies the current fingerprints before workers run. Initialize the current catalog in every process that resumes jobs before its first job check. The service registers the same catalog on creation. `requireJobAccess(context, serviceClass, jobId, reference)` checks the service, current installation, original approved revision and current tool fingerprint before a deferred effect. This local check has no RPC deadline. The original call retains its five-second deadline. Revocation prevents later admission and cannot reverse a completed effect. Terminal cleanup calls the idempotent `releaseJobAccess(context, serviceClass, jobId, reference)`. Status and cancellation remain app-defined tools with normal caller and grant checks. [Provider implementation and job lifecycle](../android-mcp-provider/README.md#authorize-a-durable-job).

## Control Settings OFF

Control turns off local access and invalidates its routes immediately. The original live OFF operation reads the current **issued** revision and persists that cutoff before sending its revoke. A cached granted revision is insufficient: a newer consent may already be pending. Retries keep the captured cutoff and cannot sample a later revision for another revoke.

Successful OFF confirms that the provider has neither a grant nor an unrevoked issued consent, followed by an independent access check. Recovery without a captured cutoff uses read-only evidence; denied access alone does not prove that a pending consent was retired. Later revisions survive an older revoke. A service without the required v2 declaration is ineligible. Control retains pending OFF records until an eligible provider supplies the required proof.

The fixture build checks that provider and client AIDL definitions match.

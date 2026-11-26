# Coordination leases

This policy replaces earlier broad phone-hold guidance. A UI lease coordinates
shared UI input. Installing an APK and running non-UI commands do not require a
UI lease. A lease does not authorize new work, force-stopping an app, interrupting
a human, or sending input into someone else's session. Expiry is not permission
to disrupt existing activity. Inspect current activity before authorized UI input;
yield to an earlier user and do not replay uncertain input.

Every topic name uses the same limits, including custom aliases, `phone`,
`device/phone`, `resource/control-phone-rpc`, and other resource names. There is
no phone-name allowlist with different limits. Optional coordination of non-UI
resources uses these same bounds; it does not create a required UI gate.

| Property | Limit |
| --- | --- |
| Default claim interval / AI input window | 60 seconds |
| Explicit claim or renewal interval | 5–60 seconds |
| Default renewal interval | 60 seconds |
| Maximum lifetime across all renewals | 300 seconds from the original `started` |

A claim expires at `now + interval`. A renewal expires at
`min(now + interval, original_started + 300)` and never resets `started`.
The response includes `lease_deadline`, the absolute five-minute boundary.
The lifetime cap is not an initial five-minute reservation. Renew before the
current interval expires; once it expires, release/renew cannot revive it.
Release promptly when done. At expiry, check ownership/activity and yield before
using a new `request_id` if more authorized UI input is needed. The engine does
not enforce fairness or a cooldown between separately acquired leases.

Claims are serialized under a SQLite writer lock. The first claimant wins;
other claimants receive owner/expiry information and a short backoff hint.
Release and renewal require both the owning actor and its matching private token.
Do not print tokens or put them in peer messages, documentation, or logs. Successful
claim tokens are machine-readable capabilities in structured results; the bridge
omits the top-level token from its human-readable text. The Python JSON protocol
still carries the owner's token so callers can renew/release it. This is not a
credential-redaction mechanism for arbitrary user-supplied message text.

A repeated claim `request_id` returns a receipt, never a new lease or an extension.
Check `acquired`, `current_owner`, and the current `expires_at`; a historical success
is not ownership. Expired/replaced receipts omit the old token and return friendly
next-step guidance. A failed claim receipt remains failed even after the topic
becomes free. Changed claim parameters under an existing ID are rejected.
Historical omitted-default receipts that stored 300 seconds can be reconciled by
an omitted-duration retry on any name. Old storage did not distinguish an explicit
300 from that default; this compatibility rule only reconciles current ownership
and never reacquires a lease. Explicit durations above 60 are rejected, including
retries of old overlong requests. Old receipt JSON remains historical evidence;
its recorded expiry does not control ownership.

Before every dispatch, lease maintenance clamps each existing row to
`min(expires, started + 300)` and deletes rows whose effective expiry is `<= now`.
This includes legacy 3,600-second holds on arbitrary names. Migration never
extends a short expiry or restarts a hold. A still-live legacy row can retain the
remainder of its original five-minute cap; migration does not reset it to a new
60-second window. Any subsequent renewal uses the new 60-second interval limit.
GC also performs this lease maintenance. There is no background timer: persisted
rows are maintained on dispatch/GC, before they can block a new claim.

Maintenance and the request run under one writer transaction with a request
savepoint. Lease maintenance happens before request validation. On a malformed
request, failed renewal, or failed requested write, the request and its other
side effects roll back, while completed lease maintenance commits. This prevents
failed requests from preserving stale legacy holds. Topic/message retention GC
and requested settings, subscription, delivery, message and receipt mutations
remain inside the request savepoint. Storage failures or process termination can
still prevent a commit; the next dispatch repeats lease maintenance. Topic idle
TTL remains independent of lease interval/lifetime.

Run the Python topics suite from this worktree (temporary databases only):

```sh
PYTHONPATH="$PWD/app/src/main/python" python3 -B -m unittest discover -s topics -p 'test_*.py' -v
```

The suite covers arbitrary aliases, defaults/limits, renewal chains, original-start
caps, migration, GC, exact-boundary expiry, failed-request cleanup, rollback,
receipt reconciliation and concurrent first-wins ownership. The bridge contains
schema/token-display tests; they require the separate native test workflow.

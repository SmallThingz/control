# USB e4/f233 provider flow — host preparation only

Root executes this **after performance**, using the exact identities in
[`inputs.template.json`](inputs.template.json). No device action, issuance,
installation, seeding, grant, API call or qualification occurred in this work.
The pinned `feature_flow.py` and its dependencies are unchanged. The existing
three scenarios and their phase sequences are retained; performance slots,
workloads, acceptance gates and retries are untouched.

## Resolve the remaining execution inputs

1. Use USB serial `MZONCYTO5DW8Y9S8`, user 0, QA
   `app.smallthingz.control.uiqa.cloud`. Reobserve UID **11519** and exact f233
   installation after performance; do not carry forward an install identity across
   a reinstall. The client resolves dedicated current UIDs and binds both APK
   hashes/first-install identities. It has no serial/expected-UID CLI option:
   root's selected transport and admission must enforce those template fields.
2. Establish the actual execution route before staging anything. The pinned
   client requires **Android UID0**, `/system/bin/cmd`, root-owned scripts and
   direct access to QA's local-controller record under
   `/data/user_de/0/app.smallthingz.control.uiqa.cloud/no_backup/`. USB shell
   UID2000 and the new shell floating helper do not supply that capability.
   Host UID0 is also insufficient. Root capability remains unverified here.
   If unavailable, a separately reviewed USB adapter is needed; parameterizing
   `--state` does not waive this requirement. No adapter is implemented here.
3. Root supplies fresh credential issuance/secret **private references**, then
   performs the normal QA provider configuration and Start. Last root observation
   was ChatGPT selected with empty Tunnel ID/Runtime Key; this does not establish
   an issued credential or active backend. Do not silently switch to the old CM
   Cloudflare plan, reuse an old credential, seed controller files or substitute
   a connector/runtime credential for the local MCP bearer. Never print secrets.
   This flow establishes local endpoint behavior, not external tunnel recovery.
4. Root verifies the frozen **24,984-byte** fixture APK identity from the JSON;
   USB installation, fixture UID and first-install identity remain pending.
   Installation/launch and fixture-dashboard fit use root's approved route.
   QA Home/Settings fit at `[40,300,1040,1900]`, 1000×1600/421dpi/rotation0/display0
   does not qualify the fixture or a consent prompt. Observe each actual prompt's
   readable fit and ownership; no fullscreen, resize or rotation fallback.
5. Resolve the staged interpreter/script/dependency paths and a fresh canonical
   **root-owned 0700** state directory in the approved private `.tmp` namespace.
   Scripts must match the three pinned hashes and be regular single-link,
   root-owned, not group/other writable files. No `/tmp`. Start output capture
   with umask **077**, create private files at first write, and keep journals and
   receipt proofs private. Do not copy old CM journals into this namespace.

The template contains explicit nulls, not executable defaults. Resolve
`pending_inputs` in a new private run input record; reject unresolved/empty paths,
literal `${...}` values, wrong serial/UID/hash, or reused state names. Keep public
`private_runtime_fields` null: the client alone obtains session IDs, pairing
scope, request keys, receipt proofs and routes and saves them in its journal.
No runtime identifier should be invented to make this template appear ready.

## Run the original three scenarios, one phase at a time

Use the JSON `argv_template` as an argument vector after resolving its paths and
selecting one listed run/phase; it is not a shell command or an automatic loop.
All three runs select `--variant long` explicitly, with their distinct state
basenames. The normal 120-second approval lifetime and receipt expiry apply.

Before **each** run, root disables only the three fixture integrations locally in
QA and applies changes if necessary. On the fixture dashboard use **Revoke /
allow new consent** for plain, missing and long; verify Consent required and record
visible cumulative counters. Return to focused QA. Keep other integrations
inactive; stop on any nonfixture active row rather than changing it. Keep the
fixture process alive and serialize this client with all other fixture callers.

| Run | Phases / manual boundary | Required outcome |
| --- | --- | --- |
| Control decline | `baseline`, `request-enable`; inspect matching disclosure, **Reject**; `resume-denial`, `denied-inactive`, `finish` | Receipt exactly `id,outcome` with `outcome:denied`; no provider grant, route or fixture call; visible counters unchanged. |
| Provider decline | Fresh reset/journal; `baseline`, `request-enable`; Control **Accept**, separate verified provider consent **Deny**; `resume-denial`, `denied-inactive`, `finish` | Completed receipt with `mcp_result:{op:request_enable,status:error,error:provider_denied}`; all inactive, no route/call; counters unchanged. |
| Accept / call / revoke | Fresh reset/journal; `baseline`, `request-enable`; Control **Accept**, provider **Allow these two tools**; `resume-enable`, `active`, `call-status`, `call-echo`; manual long-service **Revoke / allow new consent**; `revoked`, `finish` | Exact enable success, only long active, stable route and two expected tools; both calls succeed; revoke returns inactive and rejects the saved stale route without a counter increment. |

For every Control prompt verify full selected provider identity and readable long
description. The provider's separate consent must name Control QA, its pinned
signer, service long and only `fixture_status` / `fixture_echo`, in the originating
qualified Control task. Actual UI evidence must support Accept/Reject/Allow/Deny;
a receipt alone cannot prove which button was used. Never use `respond_enable`,
Settings opt-in, cancellation or synthetic input as a substitute for this flow.

Baseline checks all three inactive descriptions: plain **93** UTF-8 bytes, missing
empty, long **511**, exact normalized text from the unchanged client. Inactive
rows have no route/tools. Active checks the selected long description first
without tools, then with exactly the two read-only tool schemas and the same
route. This preserves the existing three-run coverage: **plain/missing active
metadata is not qualified by these runs**. No extra workload is silently added.

`call-status` validates fixture/variant, generation and counter;
`call-echo` must echo `QA 多言語 😀` and increment the counter by exactly one.
After manual revoke, the old route's status call must fail definitively with
`provider_denied`, `provider_disabled` or `provider_changed`. Root separately
refreshes the visible counter to establish no stale-call increment. Do not restart
the provider, reinstall, refresh the route or re-enable to obtain this result.

## Preserve queued work and evidence

The client checks the sole QA-owned IPv4 loopback listener on **18766**, active
Android mode and stable pairing scope, and guards each POST. It does not target
production 8765/8766. A pending result is `passed:false` even with exit 0:
reinvoke **only the same phase/journal** to read its original job. No poll loop or
automatic new submission. `already_complete` is cached evidence. A dispatching
record, lost response, expired proof, changed installation/scope or missing
session requires private reconciliation; preserve the original failure.
Unavailable, forbidden, unknown, cancellation and expiry never count as the
selected denial or successful stale-route rejection.

Require every phase and `finish`, not exit 0 or `flow_complete` alone. Retain
private journals and fixed diagnostic stdout plus root's matching UI evidence.
Finish closes only this client's session; root owns any later normal Stop/task
cleanup. Do not change another app, integration or foreground to clear admission.
There is no blanket phone-idle requirement. No broad process scan or inspection
of RD PID21768 is part of this plan.

Historical CM plan bytes and failures stay unchanged; its path/hash are in the
JSON. Static preparation validation is recorded separately in `validation.json`.

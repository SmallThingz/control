# USB e4/f233 provider flow — root backend, after performance

Prepared host inputs only. Root alone operates USB MZONCYTO5DW8Y9S8. No device,
credential issuance, private-data read, install, UI, grant or backend execution
occurred in this preparation. Source e4 / library e17 / QA f233 and UID11519 are
exactly pinned in `inputs.template.json`; all three original feature scenarios
and their phases remain unchanged.

## Current route and exact files

`run_provider_root.py` is a small host launcher using only the frozen f6 USB
transport (`usb_stage_install.py`). It invokes the **unchanged** Android
`feature_flow.py` (edd45d...) through `/vendor/xbin/su -c`, with pinned
`qa_recovery.py` (8cd277...) and `qa_recovery_mcp.py` (4563b...). Full hashes are
in the inputs. It does not import/run these Android modules on the host, replace
HTTP or token access, emulate private state, stage files, install or start QA.

Root reported actual UID0 via `/vendor/xbin/su -c /system/bin/id`, followed by
all eight preservation comparisons passing. Receipt location is root's
`B/root-capability-01/root-reconciliation.json`; its concrete hash is still a
placeholder here. This verifies root identity, not Android Python or backend
readiness. The former shell2000 proposal was never implemented; its status and
original plan/inputs/validation are preserved byte-for-byte under
`history/pre-root-v1/`. No shell/root gate was silently relaxed.

## Remaining concrete inputs, in order

1. Root releases performance qualification first. `root-backend.pending.json`
   deliberately has `after_performance:false`; do not execute it as supplied.
   Resolve a fresh private copy: actual ADB transport instance, same boot ID,
   current QA UID11519/first-install time, and fixture UID/first-install time.
   The launcher rechecks these before each phase and pins the serial/USB transport.
2. Identify the actual existing Android Python executable and SHA256. No Python
   path is presumed installed. Root stages the three exact scripts in a new
   canonical root-owned code directory
   `/data/local/.tmp/control-usb-provider-e4-20261124/code`, with regular
   single-link non-symlink files, no group/other write. Root prepares a fresh
   canonical root-owned **0700** sibling `state` directory. The launcher never
   stages or fixes permissions. Its read-only preflight verifies script/Python
   hashes and probes UID0 plus required stdlib imports; the unchanged backend
   then enforces its original file ownership, state, APK and proc checks.
3. Root obtains genuinely fresh provider credentials through the normal approved
   issuer, enters them privately in QA Settings, **Apply changes**, selects
   Android only and uses normal Home **Start**. Empty ChatGPT fields currently
   provide no configured route. Source `toggleSession -> start(local=true) ->
   ensureTunnelConfigured` requires real ChatGPT configuration or a Cloudflare
   connector token. No credential-free local-only normal Start was found.
   No storage seeding, direct service start, generated placeholder credentials or
   artificial grants. Preserve original issuance/connection failures.
4. Normal Start must create/load the actual QA local-controller bearer. **No MCP
   bearer export is needed:** the original Android `qa_token` reads only its
   guarded QA-owned record into memory. Connector/runtime credentials and the
   local MCP bearer are different. No token belongs in host arguments, inputs,
   stdout, screenshots or committed receipts.
5. Root admits/installs the exact fixture APK, SHA256
   `8bbda04b1b4ac1e9616e6ddd11bb43eb6b4839a881abba88bc27374a69126cbc`,
   24,984 bytes, using the approved route. No USB fixture install is claimed here.
   Root qualifies its dashboard and each actual consent prompt independently.
   QA's measured [40,300,1040,1900], **1000x1600 / 421dpi / rotation0 / display0**
   is fixed context in the profile, not a substitute for actual visible fit.
6. Root fills the profile's receipt hashes from actual root capability, staging,
   fresh issuance, normal Start and fixture fit evidence. These are operator
   provenance bindings; the launcher does not parse those receipts or infer their
   truth from their hash format. Fresh authenticated mode and real kernel listener
   UID checks remain mandatory inside the unchanged backend. Missing capability
   holds the phase; UID0 alone is insufficient.

## Invoke exactly one phase

Resolve a private **0600** profile in an existing private host directory, verify
its hash, and use a new host attempt directory for every invocation. From the
host with the already running, root-selected USB ADB server:

```sh
python3 -B "$PROVIDER_DRIVER" \
  --driver-sha256 8581a8f9f395f2a297870872f89bf7135240853d87f5bf42c2603585ae016b8a \
  --engine "$EXACT_F6_TRANSPORT" \
  --profile "$PRIVATE_RESOLVED_PROFILE" --profile-sha256 "$PROFILE_SHA256" \
  --attempt-dir "$FRESH_HOST_ATTEMPT" --scenario "$SCENARIO" --phase "$PHASE"
```

Use only the scenario/phase choices below. All paths/IDs in the pending profile
must be resolved by actual observations, not inferred from the mock tests. The
launcher creates 0700 attempt directories and 0600 metadata/stdout/stderr from
first write, even with an initial umask022. Original Android journals/locks stay
root-owned 0600 in the root-owned 0700 device directory. The launcher records an
unknown dispatch before calling the backend and retains partial raw output and
terminal metadata on errors. It neither polls nor retries. An interrupted/unknown
root command may still be executing: root reconciles it before another invocation.

The backend still performs exact installed APK/dedicated UID/first-install checks,
reads the QA private bearer with its original owner/mode/format checks, reads
actual device `/proc/net/tcp` and `tcp6`, and requires the sole QA-owned IPv4
loopback 18766 listener before every HTTP POST and session close. It uses the
actual Android loopback HTTP client. No host endpoint, inferred listener UID,
synthetic state or ownership assertion is substituted.

## Run the original three scenarios, one phase at a time

Use the host launcher arguments in `inputs.template.json` after resolving its
private profile; invoke one listed scenario/phase at a time, never an automatic loop.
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
JSON. Validation and retained failure pointers are in `validation.json`.

# Actual QA endpoint feature flow

`feature_flow.py` is a root-operated Android client for the real QA loopback MCP
endpoint. It was **syntax-checked and reviewed only** during implementation; no
phone, endpoint, runtime/UI action or synthetic stand-in test ran. The frozen
fixture APK/helper and all original build outputs are unchanged.

It reuses the exact existing `scripts/qa_recovery_mcp.py` `Client`, `qa_token` and
protocol version, plus `qa_recovery.py` package UID, APK digest, command and listener
guards. Both dependency source hashes are pinned. Their verified bytes are loaded
without a second file read or bytecode writes. It never calls process inventory,
production snapshots, exec/file tools, install, launch, settings, respond_enable,
or UI-input APIs. The only HTTP origin is the existing Client's fixed
`127.0.0.1:18766/mcp`; there is no caller-supplied origin or redirect support.

## Inputs and private state

Root must supply the **final signed main Control QA APK SHA-256** with
`--expected-qa-sha256` on every invocation, including after the pending production
source fixes are integrated. Do not supply the v7 instrumentation APK hash.
The installed fixture must match the frozen 24,984-byte APK SHA-256
`8bbda04b1b4ac1e9616e6ddd11bb43eb6b4839a881abba88bc27374a69126cbc`.
There is no flag to accept another provider APK or package.

The script also requires its reviewed file SHA-256 through
`--expected-script-sha256`. Root stages it and the two unchanged recovery scripts
through the approved transfer route. The dependency directory and files must be
root-owned and not group/other writable; code files must be ordinary, single-link
files. Supply their actual staged directory with `--qa-scripts-dir`; the default
works only when the repository's directory layout is preserved.

Reviewed feature script SHA-256:
`edd45d8106a3e886ae98d2eb4b0ce8c5ba0ec612f7b161d395bf7bc3b53cceef`.

Pinned dependency hashes:

| File | SHA-256 |
| --- | --- |
| `qa_recovery.py` | `8cd277547dbeb00ca0ee3eb7c9de4a3c44900c72b1736d2657b2c577819ba7e2` |
| `qa_recovery_mcp.py` | `4563b022aca5530b4dd76eb19d1117af11a081215f23ac81ed3848173f8887b8` |

`--state` must name a JSON file inside an already-created root-owned **0700**
directory, for example an approved `/data/local/qa-provider-flow-RUN/` directory.
The script creates root-owned **0600** state and lock files there, rejects
symlinks/hardlinks, takes a nonblocking exclusive lock, and saves with atomic
replacement plus fsync. A run is bound to script/dependency hashes, both installed
APK hashes, dedicated package UIDs, first-install identities, selected variant and
MCP pairing scope and scenario. Changed candidates or installations require a deliberately new
root-owned run; never edit an old journal to bypass its guards.

The bearer is read only from the QA-owned local-controller record into memory.
MCP session IDs, request keys, routes, job IDs and receipt proofs stay in private
state and never appear in stdout. Do not cat or attach that state, even after the
run. Stdout contains only fixed diagnostic codes, phase status, variant, numeric
QA/fixture UIDs, expected description byte counts and manual next-action text.
Unexpected exceptions emit their class name, not server messages or payloads.

## Root prerequisites

- Install the approved main QA app and the frozen test-only fixture using root's
  existing route. Start/admit the QA Android MCP backend and verify its signer
  remains the fixture's pinned Control QA signer.
- Root opens/qualifies visible windows using the reviewed floating routes. This
  client does not launch, resize or inspect any window.
- For a fresh run, disable all three fixture integrations locally in Control and
  use the fixture dashboard's **Revoke / allow new consent** for each service.
  Inactive metadata alone cannot establish that a disabled provider lacks an old
  internal grant; this manual reset is required to exercise fresh provider consent.
- Keep other integrations inactive for the tool-list portion. Metadata discovery
  is the global API; the script validates its rows but never directs an apps
  operation to another package. It stops on any nonfixture active row before
  requesting `show_tools:true`. Root must not enable another integration between
  those two discovery requests.
- Run only one fixture feature flow at a time; the exact call-counter increment
  intentionally detects interleaved calls from another client.
- Keep the fixture process alive during the consent flow. Its process-local grant
  policy deliberately requires renewed consent after process death.

The package guards use only exact QA/fixture package queries, installed APK hashes
and dedicated-UID checks. They do not inspect individual processes or touch the
protected PID. A sole IPv4 loopback listener on 18766 must belong to the resolved
QA UID before each HTTP call. Installed identities/hashes are checked at phase
entry, before each new submission and at successful phase completion.

## Phase commands

In the already-root device shell, use the selected existing Python interpreter
and root-reviewed staged paths. The example function passes all binding arguments
unchanged; these variables are paths/hashes, never credentials:

```sh
qa_provider_phase() {
  "$QA_PYTHON" "$QA_FEATURE_SCRIPT" "$1" \
    --qa-scripts-dir "$QA_RECOVERY_SCRIPTS_DIR" \
    --state "$QA_FEATURE_STATE" \
    --expected-qa-sha256 "$QA_FINAL_APK_SHA256" \
    --expected-script-sha256 "$QA_FEATURE_SCRIPT_SHA256" \
    --variant long
}
```

The root example selects `long` for the near-limit approval disclosure (511 UTF-8
bytes after normalization, within the 512-byte cap). The CLI defaults remain
`--scenario positive --variant plain`. Select `plain`, `missing` or `long` once
for the run. All three descriptions are
checked at baseline; only the selected provider is enabled/called/revoked.

| Invocation | Required result/action |
| --- | --- |
| `qa_provider_phase baseline` | Legacy static catalog and expanded schemas; live mcp_get mode/show_tools schema; all three inactive fixture descriptions exact; missing empty; long Unicode exactly 511 UTF-8 bytes, normalized and within 512; no active fixture. |
| `qa_provider_phase request-enable` | One queued apps/request_enable receipt retained privately. This only establishes a pending request, not visible UI or consent. |
| **Root manual UI** | Verify the matching visible Control prompt, approve it, then verify and approve the provider's separate consent. Preserve root's own visual/task/focus evidence. |
| `qa_provider_phase resume-enable` | Read that original job; require completed plus mcp_result request_enable/ok and the exact provider/enabled:true value. |
| `qa_provider_phase active` | Active metadata first, then nested tools; stable current route; exactly fixture_status and fixture_echo with the expected schemas and read-only annotations. |
| `qa_provider_phase call-status` | One real apps/call using the saved route; validate status content/structuredContent, variant, generation and call counter. |
| `qa_provider_phase call-echo` | One real apps/call; echo the fixed synthetic Unicode string; require one counter increment. |
| **Root manual UI** | Revoke the selected service using its fixture dashboard control. Do not reset/re-enable it afterward. |
| `qa_provider_phase revoked` | Selected service inactive with metadata only and absent from active; call through the old route must definitively report provider_denied, provider_disabled or provider_changed. |
| `qa_provider_phase finish` | Close only this MCP session after the full flow succeeds; retain private state as evidence. No app/task cleanup. |

A job with outcome `queued`, `awaiting_approval` or `claimed` remains pending on
any receipt read. In particular, `awaiting_approval` is not terminal: a subsequent
invocation re-reads its saved job, and a coalesced pending approval receipt is
accepted by `request-enable` without a second submission. The script returns
`status:"pending_repeat_same_phase"`, `passed:false`, exit 0. Root invokes the
**same phase** again; it reads the existing receipt and does not resubmit. A
completed phase returns `already_complete` when repeated, which is cached phase
evidence, not a new observation. `flow_complete` becomes true in the default positive scenario only after the
revocation/stale-route checks pass. `passed` describes the current phase only.
There is no polling loop, sleep, CPU cap or overall test deadline. Existing
Control job/proof expiry still applies: approve promptly and preserve failures.

Every new queued operation is journaled as `dispatching` before network dispatch.
A lost response, crash in that interval, missing session or expired receipt stops
the run; no request is automatically retried, no proof is printed, and no fresh
route is used to replay a call. Root must privately reconcile the operation.
`provider_outcome_unknown`, unavailable and forbidden never count as successful
stale-route rejection. This intentionally catches the pending post-call unknown
outcome fix rather than treating uncertain work as successful revocation.

The mcp_get request key is top-level; apps request keys and continuation controls
are inside `mcp.arguments`, as required by the actual source/tool dispatcher.
The original Client's generic `queued()` helper is not used because it would
place the key incorrectly for an apps call and would keep polling through the
manual approval boundary. MCP sessions remain open across phases until `finish`.

## Separate negative approval scenarios

Use a **fresh private journal** for each negative scenario and another fresh
journal for the subsequent positive run. Add `--scenario control-decline` or
`--scenario provider-decline` to every invocation; keep the same `--variant long`
and binding hashes throughout that run. The selected scenario is persisted and
cannot be changed in place. Without this option, the positive flow is unchanged.

Negative phase sequence:

1. `baseline`: same legacy/schema and three-inactive-description checks.
2. `request-enable`: one queued enable request; no automatic response or consent.
3. Root performs the selected manual decline described below.
4. `resume-denial`: read the original job until it reaches the exact expected
   terminal denial. Pending `queued`/`awaiting_approval`/`claimed` receipts cause
   `pending_repeat_same_phase`; invoke the same phase again without resubmission.
5. `denied-inactive`: require all three fixture services inactive and no active
   fixture route; verify this journal submitted no fixture tool call and saved no
   route. This phase uses metadata queries only, never `show_tools:true`.
6. `finish`: close this MCP session, retaining the private evidence. In negative
   scenarios `flow_complete:true` requires this close phase as well.

| Scenario | Root manual action | Exact terminal receipt required |
| --- | --- | --- |
| `control-decline` | Reject the matching visible Control approval prompt. | `outcome:"denied"` with only `id` and `outcome`; no `mcp_result`. |
| `provider-decline` | Approve Control, then deny the provider's separate consent. | `outcome:"completed"` with `mcp_result:{op:"request_enable",status:"error",error:"provider_denied"}` and no success value. |

This distinction follows `PhoneSession.respondToIntegration` and
`PhoneIntegrationApproval.onActivityResult`: a Control decline is terminal
`denied`, not a completed provider response. Both accepted receipts are bounded
at 16 KiB. Cancellation, expiration, unavailable, forbidden, failure, unknown,
or any successful enable result fail this negative scenario; they are not
substitutes for the selected manual decline. The receipt cannot prove which UI
action caused denial; root's matching visible-interaction evidence remains required.

Only the negative phase names are allowed in a negative run. It never dispatches
`apps/call`, `apps/tools`, `respond_enable` or a grant operation. The public
`fixture_calls_submitted` count covers this client's private journal, not unseen
calls by other clients; root may separately inspect the fixture's visible counters.
No replay or fresh-route recovery is enabled by the negative scenarios.

After `finish`, root manually disables the fixture integration if needed and
uses **Revoke / allow new consent** on the selected fixture service (provider
Deny persists until reset). Use a different state file and omit `--scenario` or
select `positive` for the full positive flow. Do not reuse/edit the negative
journal or have the client reset grants. The normal 120-second request lifetime
and receipt-proof expiry still apply; neither scenario extends them.

## Implementation validation limits

Only Python parsing/compilation in memory, source review against the current
native bridge contracts, exact dependency hashes, diff checks, and unchanged
fixture artifact hashes were checked here. No new unit/mock tests were added.
The first execution against a root-approved final candidate is the actual feature
validation; this script's existence is not evidence that any device case passed.

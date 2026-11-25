# CM provider UI/backend support — source only

Averroes is the sole CM operator after root's handoff. Halley owns only this
directory. No device calls, credential issuance, app/library edits or backend
execution occur here. CM target remains f233/e4/e17, QA UID10716; F1/USB and
Newton/Darwin/Linnaeus product changes are outside this packet.

## Current backend and credential route

The existing successful staging receipt is
`../control-cm-provider-e4/evidence/control-cm-provider-staging-result.json`.
Device BASE is `/data/local/.tmp/control-cm-provider-e4-20261124`, root0700;
`code` contains root-owned0600 single-link scripts:

| File | SHA256 |
| --- | --- |
| feature_flow.py | edd45d8106a3e886ae98d2eb4b0ce8c5ba0ec612f7b161d395bf7bc3b53cceef |
| qa_recovery.py | 8cd277547dbeb00ca0ee3eb7c9de4a3c44900c72b1736d2657b2c577819ba7e2 |
| qa_recovery_mcp.py | 4563b022aca5530b4dd76eb19d1117af11a081215f23ac81ed3848173f8887b8 |

`control_qa_ops.py` was a handoff placeholder, not the staged dependency name.
Existing Python is `/data/data/com.termux/files/usr/bin/python`, previously
bound SHA3bb14754d30d7ba58b2ab90d7b39799371cf308c493efd80c0f20a105698e055.
Operator freshly verifies paths, ownership, hashes and actual installed identities.
Staging established no credential issuance, backend start or provider success.

Fresh issuer: `/workspace/control/.tmp/provision-control-qa-quick-tunnel.py`,
SHA72f4abcf2ec29553490e5e621daddd5225fa785be132a26bc1b688dde41954a8.
Run once with `--provision --output-parent <existing private .tmp directory>`
immediately before normal setup/Start. It uses standard-library Python/TLS and
one empty-body POST to `https://api.trycloudflare.com/tunnel`, User-Agent
`cloudflared/2026.10.7`, Content-Type application/json, no account credentials,
redirects or automatic retries. Only validated provider-issued a/s/t material is
encoded as the connector token. It prints only the new receipt path; response
and token files remain private0600 in a new0700 directory. Preserve rejection,
Retry-After and unknown outcomes; no blind resubmission or fabricated credential.
`issued_unverified` is not edge or recovery acceptance. Issuance was not run here.

Normal UI: Settings → Provider → Cloudflare → masked **Cloudflare connector
token** editor → **Apply changes** → Home → **Android only** → **Start**.
The **Client token** is a separate local MCP bearer; never paste the connector
there, reveal either token, seed app storage, invoke a service directly or clear
FLAG_SECURE. Notifications use only the normal QA Android permission choice.
Do not add accessibility/overlay/root/Shizuku/Termux grants. Use the operator's
private normal text-input route; this packet never handles or exports token bytes.
If protected Settings cannot be captured, keep that limit and use actual visible
normal UI; do not disable protection to obtain a hierarchy or screenshot.

## Pure semantic planner and exact owned context

`semantic_guard.py` performs no I/O. Supply the separately hash-loaded **core391**
(`../control-cm-provider-e4/launch_owned_cm.py`, SHA391daf7b958db9395e1244c1dab8cd0b0de19207e70e3c63617280140ed4f7c2).
The explicit allowlist also accepts wide core91adffd3b8cc0615a99c7b1ca9b34a67620f77b3262555b33e899d92879c6e10
(`../control-cm-provider-e4/wide-helper-01/launch_owned_cm_wide.py`). Its only
source differences are the helper hash and main's geometry admission; every
other function/class AST, including projection and protected-task checks, matches.
The operator must hash-check the actual loaded bytes against the exact
`binding.core_sha256`; this pure planner does not inspect or load modules itself.
Loading actual391 for UI projection while retaining a separate91ad launch record
is also valid. Never relabel loaded91ad bytes as391. The source change accepts
one additional exact projection implementation; it does not admit a new window.
Use `context(core, raw, binding, identities)` on fresh raw dictionaries in core's
existing shape, before and after the exact XML capture. It reuses the core's
task/focus/input/conflict parser, preserves hidden8831 and checks actual QA root,
same task, Activity/window token, user, UID, PID, frame and display0. It does not
hardcode landscape, pixel width, density or a logical-to-physical transform.

The operator creates a private binding from its actual admitted owned record:
schema `control-cm-owned-ui-binding-v1`, core_sha256, qa_task, qa_activity,
focus and input (exact core projection dictionaries), protected_8831 (core's
protected snapshot). `identities` contains freshly observed `qa:{uid,sha256}`;
provider consent also needs the actual `fixture:{uid,sha256}`. These are explicit
input contracts, not a claim that a pending task/window/PID is already known.
Do not fill them from expected constants without observing actual identities.

For a new consent window, independently bind its current focus/input tuple;
keep the existing QA root task/activity. `consent_origin_reviewed:true` is allowed
only after owner review. The guard also requires the actual consent Activity's
launchedFromUid10716/packageQA and same QA-owned task. The fixture APK must be
8bbda04b1b4ac1e9616e6ddd11bb43eb6b4839a881abba88bc27374a69126cbc.
No old QA window token is relabeled as a consent window. Fixture dashboard reset
is a separate owner-qualified window; this planner does not open it.

Call `plan_tap(xml_bytes,binding,before,after,label,required_text=(),allow_parent=False)`.
It returns one `/system/bin/input -d 0 tap x y` argv without executing it.
Exact text/content-description matches must be unique and enabled; no fabricated
resource IDs or first-match fallbacks. A parent click is opt-in, uses only the
nearest clickable ancestor and rejects competing clickable descendants. Password
nodes, off-frame bounds, ambiguous labels and changed context hold. Screen bounds
must fit the observed input frame; missing or inconsistent transforms remain held.
The chosen tap point must also lie inside every ancestor of the clickable target,
using exclusive right/bottom edges. This closes the ef8c parent-center clipping
gap; original source and 21-pass controls remain retained, along with the new
synthetic regression that failed against that original source. It is not an
observed Android misclick or device reproduction.
Control Accept/Reject requires full long-provider identity/disclosure; provider
Allow/Deny requires the exact QA signer, service-long and two-tool disclosure.
This does not prove the operator visually read a scrollable disclosure.

Start additionally requires owner-recorded actual normal Settings Apply,
Android-only selection and normal notification choice in `start_prerequisites`.
Those are truthful observations, not flags to set merely to pass the guard.
No secret editor-input planner is provided. The core's normal-button guard holds
while IME is shown; the operator must separately qualify credential input and
normal IME dismissal, not bypass that hold or mutate the parser in place.

Standard Android capture route: use `/system/bin/uiautomator dump` with an explicit
NEW private XML path under BASE/state, not an assumed `/dev/tty` in a pipe-only
root shell. Retain command stdout/stderr/exit, actual XML bytes and hash; require
a new parseable file, not just exit0. Capture PNG using normal screencap with
preopened private sinks. Keep raw private captures on-device; do not publish
credentials. Native CM ui/windows is app-scoped and is not evidence of global
QA visibility. AOSP's CLI reads the active window on the default display; it may
fail before producing XML, and the dump is not a task inventory.
See [AOSP DumpCommand](https://android.googlesource.com/platform/frameworks/testing/+/refs/heads/main/uiautomator/cmds/uiautomator/src/com/android/commands/uiautomator/DumpCommand.java)
and [AOSP XML dumper](https://android.googlesource.com/platform/frameworks/testing/+/refs/heads/main/uiautomator/library/core-src/com/android/uiautomator/core/AccessibilityNodeInfoDumper.java).

Owner execution order: fresh context → one dump → fresh context → semantic plan
and screenshot review → fresh context immediately before one input → retained
unknown intent → streamed terminal/partial raw result → new context and actual
postcondition. No loop, retry, computed timeout or task cleanup is provided.
Each changed window or ambiguous/unknown outcome requires actual reconciliation.

## Exact flow order and acceptance boundaries

`phase_commands.py` returns bound argument lists, never executes them. Use
`phase_argv(scenario,phase,attempt)` with one fresh attempt name per deliberately
new run. It names BASE/state/ATTEMPT-SCENARIO-long.json in the existing root0700
directory. The client itself creates0600 locked journals; never edit or export
their session IDs, request keys, routes or proofs.

| Scenario | Phases and normal UI boundary |
| --- | --- |
| control-decline | baseline, request-enable; matching Control **Reject**; resume-denial, denied-inactive, finish |
| provider-decline | baseline, request-enable; Control **Accept**, matching provider **Deny**; resume-denial, denied-inactive, finish |
| positive | baseline, request-enable; Control **Accept**, provider **Allow these two tools**; resume-enable, active, call-status, call-echo; dashboard long **Revoke / allow new consent**; revoked, finish |

These are three scenarios, with two distinct negative outcomes, not three
implemented negative scenarios. Before EACH, normally disable fixture
integrations in Control+Apply, revoke all three fixture grants on the dashboard,
and record counters. Keep other integrations inactive and the fixture process
alive. All three baseline descriptions are checked (93/0/511 UTF-8 bytes).
Do not reset again before the positive stale-route revocation check.

Before every HTTP POST the client requires a sole QA-owned IPv4 loopback18766
listener, installed QA/fixture hashes+dedicated UIDs, initialized authenticated
MCP session and connected Android mode. The local bearer is read only in memory
from the QA-created local controller; it is never seeded. Stable32hex
request_scope and positive request_time bind each new request. Production
8765/8766 are not HTTP targets. Missing controller/listener/mode is a normal
Start prerequisite hold, not a reason to write storage or bypass admission.

`pending_repeat_same_phase` means passed:false even with exit0; deliberately read
only that SAME phase/journal. `already_complete` is cached evidence. Never replay
unknown dispatch or expired/missing proof/session; preserve original outcomes.
Control decline requires denied without mcp_result; provider decline requires
completed/request_enable/error/provider_denied. Cancellation/expiry/unknown are
not declines. Positive requires real status/echo counters, then inactive metadata
and definitive old-route rejection after UI revoke; separately inspect visible
counters and close the client with finish.

`local_tool_argv()` is a separate existing authenticated local exec/read/write
exercise, not the provider scenario or a recovery claim. Its two loopback
listeners18765/18766 must belong to QA, and it leaves one named synthetic QA file.
Edge/recovery additionally requires the exact QA connector's /ready HTTP200,
readyConnections>0 and same issued credential across the intended recovery.
No staging receipt or local provider pass proves that. Coordinate any new product
state/Binder/client or lifecycle code with its assigned owners; this packet does
not change those implementations.

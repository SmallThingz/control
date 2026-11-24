# Root outer runner — prospective, host-tested only

`root_wrapper.py` wraps the **prospectively bound** `run_interface.run_slot`. It does
not change a binding, campaign order, acceptance gate or earlier failure. It has
not been run on CM. Root alone stages reviewed files, qualifies physical fit and
IME, records campaign start review, and decides whether to invoke a bound slot.
No install, input, task cleanup, normalization retry, orientation change,
authentication or relay operation is provided by this wrapper.

The wrapper accepts only final candidate
`f23305fa1652303d7d1855ffece459188a9dafc9c168459f54f138badf023c4e`
from source `e4c20fbc9f47c9e24ac130fb42bb85cf97798ed9`, library
`e17bec64e38a2d4f1758f993dc1199a57b321a1a`,
or baseline
`eae025ec3b49f729c2c379504bb19eb20378b7980a0bb61c8dba72f796894c79`,
with their recorded source/library identities and common-v8 observer
`bf76b282748ace5f28b88cd596ad5b751209fe932db77121308736d45a6561cb`.
Installed QA and observer hashes are observed again for each sample. QA UID is
always derived from q8cd installed-package metadata, never a historical constant.
The new installation's before sample supplies the file/UID baseline for this
invocation; no old preference hashes or old UID are imported. A missing CE area,
onboarding metadata file or installed QA APK holds preflight; the wrapper does
not create, normalize or repair it. File presence/hash consistency does not
establish completed, usable onboarding. Root must separately qualify normal
flow, fit and actual IME for this candidate; historical failures remain visible.

Root authorized this exact candidate after signing, 16K alignment, unchanged
unsigned payload and full current Control QA audit passed. The local
`.tmp/control-final-e4/control-uiqa.apk` was independently rehashed here:
**34,564,441 bytes**, SHA-256 matchingf23305fa above. The retained signing receipt
binds e4/e17, unsigned APK
`682d85334e5d0caf58b237028896f1fbd805cd67915c1761f5d2e9097a038341`, and certificate
`52e99e059ac6720c9e09ff33766dca5eb90d97cead0ffa3566c60f18c7d01654`.
Old090, old439 and mixed old/new candidate triples are rejected. This identity update
does not establish ABI, actual fit/IME or normal-flow acceptance and creates no
binding02. Wrapper SHA-256 after the update:
`e362e55762d065c4876ad6047c232b71106f2d5b0302753508f1abb71c361694`.

The exact22,006-byte historical107 wrapper is preserved in
[`history/root_wrapper-107-090.py`](history/root_wrapper-107-090.py), SHA-256
`3d9d79bfdad22577d50716e648bc742840449b39b971c4028695b306729b6264`.
It remains historical090/107/e17 code, not the e4 entry point. Existing107
templates, proofs and binding01 are unchanged. Root relays the new active digest
to Kant for prospective IME `WRAPPER_SHA` and Averroes for diagnostic `ROOT_SHA`;
their driver/staging changes are separate owned work, with no campaign start.

The recovery module is pinned to `scripts/qa_recovery.py` SHA-256
`8cd277547dbeb00ca0ee3eb7c9de4a3c44900c72b1736d2657b2c577819ba7e2`.
The updated dispatch-freshness adapter SHA-256 is
`f07dfda6c5a4a8818d23d78dd5f72c4a27df266fef8dfcfcdd7451e4aecdadad`.
The wrapper pins this digest and rejects older adapters before module execution.
Archived binding01 keeps its original adapter
`d1c6ed02e61eaafb25c85a634abe4dc7ee4653aca1b33aa402c504f3e6393a65`
and every existing plan/interface/digest unchanged. Root must create a new
prospective binding before using this wrapper; this change creates none.
Pass the exact reviewed `planned-invocations-v8.json` via `--plan` with its hash,
the **actual plan's** `root_wrapper_adapter.sha256`, and each slot's
`root_wrapper_run.sha256` to the CLI. The wrapper joins the staged interface to
that plan: unique slot ID/sequence, matching ID/sequence/mode/pair/role/raw path,
prospective status, and exact adapter/interface digests. Host descriptor paths
are not interpreted as staged device paths. The wrapper verifies bytes before executing
its adapter/recovery modules, and executes those same bytes without reopening
for import. Staged inputs must be absolute, non-symlink, regular root-owned
files without group/world write permission. The staged helper is also verified.

## Read-only preflight CLI

Root uses its existing Python executable with `-B` and existing staged absolute
paths. Values below are operator-supplied variables, not device observations:

```sh
"$qa_python" -B "$qa_wrapper" preflight \
  --plan "$qa_plan_json" --plan-sha256 "$qa_plan_sha256" \
  --interface "$qa_run_json" --interface-sha256 "$qa_run_sha256" \
  --adapter "$qa_adapter" --adapter-sha256 "$qa_adapter_sha256" \
  --qa-recovery "$qa_q8cd" --observer "$qa_common_v8_apk" \
  --admission "$qa_admission_json" --admission-sha256 "$qa_admission_sha256"
```

`preflight` creates **no directories or files**, calls no adapter/helper/probe,
and does not consume the attempt. It checks installed identities, inactive QA
service, absent QA ports/listeners, no QA tasks, the fresh admitted foreground,
rotation, hidden IME and an empty **current** recording section. Historical audio
recording events are not current recording. Unknown/ambiguous dump formats hold.
It also runs the recovery self-comparison gates, including onboarding metadata
presence and observed production process/listeners. It never demands whole-phone
idle: a busy video app is permitted when it is the exact admitted foreground.

The root-owned admission JSON has **exactly** these fields. This example is a
schema illustration with deliberately unusable digest/time placeholders, not
an admission or a request to change phone state:

```json
{
  "schema": "control-perf-root-admission-v1",
  "authorized": true,
  "plan_sha256": "ACTUAL_REVIEWED_PLANNED_INVOCATIONS_SHA256",
  "interface_sha256": "ACTUAL_SLOT_RUN_JSON_SHA256",
  "adapter_sha256": "ACTUAL_BOUND_ADAPTER_SHA256",
  "qa_recovery_sha256": "8cd277547dbeb00ca0ee3eb7c9de4a3c44900c72b1736d2657b2c577819ba7e2",
  "observer_sha256": "bf76b282748ace5f28b88cd596ad5b751209fe932db77121308736d45a6561cb",
  "fixture_sha256": "ACTUAL_BOUND_FLOATING_REFERENCE_SHA256",
  "boot_id": "ACTUAL_CURRENT_BOOT_UUID",
  "foreground_component": "app.morphe.android.youtube/app.morphe.android.youtube.morphe_play_black_1",
  "rotation": 0,
  "not_before_wall_ms": 0,
  "expires_wall_ms": 0
}
```

`authorized` must be the JSON boolean `true`. The plan digest must match the
supplied reviewed manifest. The selected plan entry's exact interface digest binds
its existing nonce, logical `fixture.launch_rect`, helper, geometry, mode, arm and
source identities; there is no duplicate bounds/nonce override in the admission.
Use the matching reference digest. The only tuples are display 0, density 464,
**1220×1952 @0**, **1220×1830 @1**, or **1220×1830 @3**. The selected tuple and
origin are fixed by the bound interface. A fresh portrait-0 observation cannot
admit a rotation-1 interface: root must supply an appropriately qualified binding,
without editing the old binding or selecting a fallback after admission.

Root records actual current boot/focus/rotation and start authorization. Admission
is valid for at most **60,000 ms**, and the complete observation must fit within
that interval. A monotonic observation-age check also rejects samples older than
60 seconds. The required `dispatch_freshness(preflight)` callback rechecks the
same saved guard observation and admission immediately before instrumentation
`Popen`, after helper probe/receipt and stdout setup. It reads only the clocks
and in-memory evidence; it does not observe the phone, write files or renew the
admission. These are pre-start freshness checks, not workload deadlines or new
performance budgets. Use the actual fresh foreground; the example video component
is not a built-in allowlist or a current-state assertion. There is no QA UID field.

Both CLI modes print `control-perf-root-wrapper-summary-v1` JSON with `status`,
`evidence_complete`, `launch_dispatch_consumed`, `requires_root_reconciliation`,
redacted `errors:[{stage,type}]`, `physical_performance_acceptance:false`, and a
scope statement. Exit 0 means all wrapper checks completed; exit 1 means held.
Preflight success is `preflight_ready`; it is not capture or performance acceptance.
Arbitrary exception text and foreground/private metadata are not printed.

## Run and retention

Use the same arguments with mode `run`, adding:

```sh
--output-parent "$qa_existing_owned_attempt_parent" \
--evidence-dir "$qa_new_separate_outer_evidence_dir"
```

Both parents must already exist and be root-owned, non-symlink directories without
group/world write permission. The new outer evidence directory must not overlap
the adapter attempt tree; a sibling is appropriate. Nothing is overwritten or
resumed. Input/hash/path rejection before observation is a held invocation with
no adapter call. Once the output locations are validated and the new outer
directory exists, `run` observes before and attempts after observation in `finally`,
even on admission failure, adapter error, incomplete output or an interrupt.

After input validation, CLI `run` sets a scoped process umask of **077** before
any output creation, including the bound adapter's writes. Newly created receipts
and `stdout.txt` are **0600**, in root-owned **0700** attempt/outer directories,
including failed-run evidence. The caller's umask is restored in `finally`.
This satisfies the uploader's existing private-file contract at creation time:
no uploader relaxation, post-hoc chmod, input-file normalization or adapter
mutation. Read-only `preflight` neither changes the umask nor writes files.

Unrecoverable termination or storage failure cannot guarantee retained evidence;
write failures are held and report `evidence_complete:false` when reporting remains
possible. No missing bytes are fabricated and no files are deleted.

Initial admission occurs **outside the attempt directory**. A later guard sample
is collected inside `run_slot` before helper probe/instrumentation; it rechecks
admission and before/guard preservation. Any failure **raises**, never returns a
truthy `{"allowed":false}` object. Evidence-write latency is included in the final
guard freshness check; the non-I/O dispatch callback covers the subsequent probe
and stdout setup. On expiry it raises before `Popen`: keep `probe.json`, empty
`stdout.txt`, `not_started` orchestration and all available before/guard/after
evidence. The slot directory remains consumed for replay purposes; no helper
launch or automatic admission renewal/retry occurs. No wrapper sampling, disk setup or review callback is
inserted between armed status and the adapter's one helper launch in the existing
15-second creation rendezvous. The workload itself has no wrapper timeout.

Outer evidence comprises `before.json`, `admission.json`, `run-interface.json`,
`before-checks.json`, `guard.json`, `guard-preservation.json`, `adapter-receipt.json`,
`after.json`, `preservation.json`, and `outer-receipt.json`, as available. The outer
receipt records the supplied plan/interface/adapter/admission hashes and pinned q8cd/v8
hashes. Failed comparison booleans are retained. Samples contain reduced metadata;
raw unrelated audio/IME/window dumps are not retained. Original adapter files,
partial `stdout.txt`, failed/unknown receipts and raw tails remain in the exclusive
attempt directory. Transfer/analyze those exact bytes through the existing root
workflow; the outer runner neither pools nor retries attempts.

After checks keep q8cd's inactive/file/process/listener gates, exact production
and listener sample equality, no QA tasks, and restored physical state. Admission
expiry does not limit an already admitted workload. `orchestration_complete`
means the adapter finished with a complete transcript and these point checks; it
**does not interpret JUnit/workload success or relax strict performance gates**.
Unknown terminal/dispatch outcomes require root reconciliation; the wrapper does
not signal any process or perform cleanup. Physical fit, actual IME, first-frame
claims, campaign start/order review, continuous isolation and production acceptance
remain outside this host implementation.

## Host validation and review

Run from the existing owned worktree; temporary synthetic fixtures use its `.tmp`:

```sh
python3 -B -m unittest discover \
  -s docs/qa/20261124-control-app/performance/campaign2-binding \
  -p 'test_*.py' -v
```

The new tests execute the real adapter with mocked subprocesses, q8cd comparison
with synthetic snapshots, and real local hash/path validation with synthetic root
ownership. They cover both admitted apps, all three geometries, mutable identity,
wrong hashes, stale/false admission, dynamic UID, busy-video focus, absent-service/
port/task gates, guard raises, failed/partial/unknown runs, raw-tail retention,
after observation on failure, failed comparison retention, replay refusal and
redacted CLI output. No Android command or build is executed by these host tests.

Own source review corrected first-read hashing (ignore access-time changes while
checking identity/content metadata), restricted app/source identities, bounded
admission freshness, and retained failed preservation check details. Original
qualification failures and all strict numerical/workload gates are unchanged.

The independent root review in `.tmp/control-campaign2-start-review-notes.md`
was read before finalization. Its truthy-refusal probe is addressed by raising
guards; its receipt-to-slot gap is addressed at dispatch by exact plan/interface
byte binding (including nonce/bounds). Root still owns actual start-review
authorization, the immutable global campaign ledger/order, its single-owner
execution lock and stable attempt parent, uniqueness across all slot nonces,
and the later join of armed/terminal/final receipts to each exact bound slot.
The wrapper does not claim the analyzer enforces those responsibilities.

Validation after the manifest check: **58 host tests pass** (35 new wrapper,
23 existing binding/adapter), **0.556 s**, exit 0. Retained local log:
`.tmp/root-wrapper-plan-tests.log`. Earlier 32-test and 55-test passes remain
separate local logs. These are synthetic implementation checks, not CM evidence.

The independent review reproduced a stale start after a slow helper probe on
`a5dc303`. Its regression first failed with `orchestration_complete` instead of
`held`. After the dispatch callback fix, **64 host tests pass** (40 wrapper,
24 binding/adapter), **0.649 s**, exit 0. New tests cover slow-probe wall expiry,
monotonic age independently, both clocks, delayed stdout setup, required callback
and rejection of a legacy adapter even with internally matching plan/admission
hashes. Expired starts retain probe/metadata/empty raw evidence with no
instrumentation or launch; expiry during an already-started workload remains
allowed. Existing guard, dynamic UID, one-shot dispatch and raw-tail tests pass.

Root subsequently identified inherited umask022 creating adapter outputs as0644,
which the strict uploader refuses. The new CLI/output integration regression
first reproduced `stdout.txt` mode0644 instead of0600. After scoped CLI umask077,
**67 host tests pass** (43 wrapper, 24 binding/adapter), **0.633 s**, exit 0.
Three additions exercise successful and failed real CLI/adapter file creation
from umask022 (all 16 output files0600, both directories0700, owner unchanged,
incoming umask restored), plus read-only preflight with no writes/umask change.
Input/hash validation and filesystem writes are real; device observation and
subprocesses are mocked. chmod/fchmod are forbidden in these regression tests.
The adapter digest and all immutable binding01 bytes remain unchanged.

For the exact090/107/e17 candidate update, the new real-CLI preflight regression
first failed against the old439 pin (exit1 instead of0). After changing only the
candidate triple in executable wrapper code, **69 host tests pass** (45 wrapper,
24 binding/adapter), **0.710 s**, exit0. The second regression supplies internally
consistent staged plans/interfaces/admissions for old439 and each mixed triple;
all are held before device observation, helper/instrumentation or output writes.
Existing baseline/all-three-geometries, freshness and starting-umask022 tests
also pass. Log: `.tmp/root-wrapper-090107-tests.log`. Device observations and
subprocesses remain mocked; this is no physical campaign result.

For the f233/e4/e17 update, the exact-candidate CLI preflight regression first
failed against the old090 wrapper (exit1 instead of0). After changing only the
candidate APK/source literals, **69 host tests pass** (45 wrapper,24 binding/adapter),
**0.687 s**, exit0. Identity refusal now covers both historical090/107 and439/673
triples plus every distinct one-field old/new mixture. They fail before device
observation or output writes; unchanged baseline/geometries, dispatch freshness
and private-output checks also pass. Log: `.tmp/root-wrapper-f233-e4-tests.log`.
The historical107 wrapper and f07 adapter hashes remain unchanged.

# Independent review of root wrapper a5dc303

**Changes requested before treating this wrapper as enforcing fresh admission.**
One reproduced dispatch-time freshness gap remains. The guard-raising, staged
plan/interface binding, dynamic UID and available failure-retention mechanisms
otherwise pass the reviewed host checks. Root alone coordinates the wrapper
author; this review changes no implementation or campaign artifact.

Reviewed commit `a5dc30343ebc5a680c132a715661417a97e6c0ec` in the existing
`/workspace/control/.worktree/performance-campaign2-binding` checkout. Its three
changed files are `root_wrapper.py`, `test_root_wrapper.py`, `ROOT_WRAPPER.md`
under `docs/qa/20261124-control-app/performance/campaign2-binding/`.

## P1 — admission may expire before instrumentation dispatch

The final freshness check is `root_wrapper.py:324`, inside the raising guard.
The bound adapter subsequently hashes the helper, runs its synchronous probe,
saves the probe receipt, and opens stdout before `Popen` at
`run_interface.py:191`. None of those operations rechecks admission expiry or
monotonic observation age. The probe has no time bound.

**Reproduced with mocked subprocesses:** advance both wall and monotonic clocks
61,000 ms when the helper probe returns. Instrumentation still starts **2,011 ms
after admission expiry**, followed by the helper launch. Result is
`orchestration_complete`, `errors:[]`, one instrumentation call. No real wait,
Android command or phone interaction occurred. The 58 existing tests pass and
do not cover this interval; their expiry-during-workload test is a different case.

Root should request a final non-I/O freshness/authorization check immediately at
the instrumentation-dispatch boundary, after probe/receipt/setup work. Expiry
must hold before instrumentation and retain the attempt/probe evidence, without
retry. Keep the 60-second rule and existing workload duration unchanged; do not
renew an admission automatically, add a workload timeout, or put a check in the
armed-to-helper launch path. If the bound adapter changes, preserve existing
adapter/binding bytes and bind the newly reviewed adapter prospectively.

Minimal executable host reproduction from that worktree (all subprocesses and
device snapshots are mocked by the existing test fixture):

```sh
PYTHONDONTWRITEBYTECODE=1 python3 -B - <<'PY'
import sys, time
from pathlib import Path
from unittest.mock import patch
sys.path.insert(0, str(Path('docs/qa/20261124-control-app/performance/campaign2-binding').resolve()))
from test_root_wrapper import WrapperTest
import root_wrapper as rw
t = WrapperTest(); t.setUp()
try:
    rw.load(t.args)
    clock = [time.time_ns(), time.monotonic_ns()]
    dispatched = []
    helper = t.helper_call
    def probe(argv, **kwargs):
        result = helper(argv, **kwargs)
        if argv[3] == 'probe':
            clock[0] += 61_000_000_000
            clock[1] += 61_000_000_000
        return result
    def start(argv, **kwargs):
        dispatched.append(clock[0] // 1000000)
        return t.start_call(argv, **kwargs)
    t.helper.side_effect = probe
    t.process.side_effect = start
    with patch.object(rw.time, 'time_ns', side_effect=lambda: clock[0]), \
         patch.object(rw.time, 'monotonic_ns', side_effect=lambda: clock[1]):
        result = t.operate()
    assert result['status'] == 'orchestration_complete'
    assert dispatched[0] > t.admission['expires_wall_ms']
    print('REPRODUCED: expired admission still dispatched instrumentation')
finally:
    t.doCleanups()
PY
```

## Disposition of the prior six probes

| Prior probe | a5dc303 result / remaining responsibility |
| --- | --- |
| v8 synthetic control | Both arms and all three admitted profiles pass host load checks. No device/fit claim. |
| Invalid start-review/plan descriptors ignored by analyzer | Dispatch now verifies the plan bytes and selected interface/adapter digests. Campaign `start-review.json` is not an input; root must validate and register it separately. Per-slot `admission.authorized:true` is not proof of campaign approval. |
| Full-mode AB before active cohorts | Actual global ledger/order is deliberately outside this wrapper. Root still enforces active AB/BA/AB/BA/AB then full AB, without skipped/reordered slots. |
| Sequences start at ten | Still accepted when interface and plan consistently say 10; independently reproduced through `load`. Root's immutable global ledger must enforce 0–11. Unique slot IDs/sequences alone are not chronology. |
| Reused nonce/unbound reference | Changing the staged nonce without changing the selected plan digest now holds. Exact run bytes bind nonce/reference/bounds at dispatch. Cross-slot nonce uniqueness and later armed/terminal/final receipt-to-slot joins remain root checks. No claim the analyzer gap was repaired. |
| Nonempty failed guard plus missing JUnit | Guard failures now raise; the real adapter retains the failure and performs no probe/instrumentation. Missing/failed JUnit remains outside orchestration parsing, correctly delegated to strict analysis; `orchestration_complete` must never become a workload pass. |

These explicit external responsibilities are not additional source-change
requests. Root must actually enforce them rather than interpret a host pass or
admission boolean as evidence that they occurred.

## Requested operational checks

- **Dynamic UID:** uses installed package metadata through pinned q8cd; no old
  UID10709 requirement. Existing success test uses UID10842. Additional mocked
  change 10842→10843 between before/guard held with
  `qa_uid_preserved:false`, zero probe calls and zero instrumentation calls.
  New UID10716 is therefore not inherently blocked. This establishes per-run
  preservation mechanics, not continuity of data from the removed installation.
- **60-second admission:** exact true boolean, bound plan/interface/adapter/
  fixture hashes, boot/focus/rotation, wall window and monotonic age are checked.
  Evidence-write latency is checked inside the guard. The P1 interval above
  remains uncovered. Expiry after valid workload start correctly does not impose
  a workload timeout.
- **Failure retention:** run mode retains available before/guard/after metadata,
  failed comparison booleans, adapter receipts and raw stdout/tails. After-sample
  attempts occur in `finally`; unknown outcomes/interruptions require root
  reconciliation. Writes fail closed with incomplete-evidence reporting; no
  bytes are fabricated/deleted. Read-only preflight and load failures intentionally
  do not retain sample files; their redacted CLI summary is not a full snapshot.
- **Armed path:** the outer wrapper adds no sampling, evidence setup or callback
  between the complete armed status and the existing helper launch. The unchanged
  adapter still performs its pre-existing stdout retention and helper receipt
  I/O; this is not a claim of literally zero I/O in the whole adapter path.
- **Onboarding semantics:** q8cd checks presence/hash consistency of
  `rc.onboarding.xml`, not completed usable onboarding. `ROOT_WRAPPER.md`'s
  “current onboarding fixture” wording should explicitly say metadata presence
  only. Root's actual normal-flow/fit admission remains necessary; `preflight_ready`
  cannot establish that the current giant-Continue defect is fixed.
- **Fresh installation identities:** the wrapper intentionally pins final439 /
  source67361ac / libraryb264 and common-v8. A corrected app/library build will
  be rejected until its actual identities are prospectively reviewed and bound;
  do not bypass the check or merely relabel an old receipt. If the observer changes,
  requalify the same new observer against both exact arms before a new campaign.

## Separate current app hold — latest root observation

Root reports that actual fresh-install normal onboarding shows a **giant Continue
pill covering all content after settling**. This is an observed app defect, not
the earlier no-launch preflight rotation failure. Boole is investigating
`ReverbPermissionOnboardingScreen`; the root cause/fix and any new library pin
or build are not established by this review.

**No further actual performance work until fixed and requalified.** Preserve the
normal-onboarding defect receipt, IME attempt1 guard failure, manual floating v1
preflight failure, and all earlier failures. All existing campaign bindings stay
immutable and unstarted. The previous notes/draft remain unchanged historical
bytes; this addendum supersedes their readiness narrative. No new binding,
authorization, actual capture, app/source edit or build was performed here.

After a real fix, root needs actual signed APK/source/library/observer identities,
source/build/signer/native provenance and exact pairing review, successful normal
onboarding/flow and current fit, followed by prospective material-change/start
review. Baseline, all 12 slots, workload, gates and retry policy remain unchanged.

## Validation and hashes

Fresh independent run: **58 tests pass (35 wrapper + 23 binding/adapter),
0.695 s, exit 0**. Four additional mocked probes: wall-expiry after probe and
61-second wall+monotonic probe delay reproduce the gap; UID drift holds before
probe; coherent sequence10 remains accepted as documented. No CM/RD/process
inspection, app-source changes or builds. Worktree remained clean.

| File | SHA-256 |
| --- | --- |
| `root_wrapper.py` | `efbae16fa24a463810bc2a6e83d90b194a39bec211abbc3145b3cb2d4232804f` |
| `test_root_wrapper.py` | `54ff741a52331f4ad4c0dadbf084994f3c07247dd86dda75e89d6a71a126e7d8` |
| `ROOT_WRAPPER.md` | `2abd68598edda31da09b1e4df51ffe831675da3a987f76dc28c89ea927c977ff` |
| unchanged bound `run_interface.py` | `d1c6ed02e61eaafb25c85a634abe4dc7ee4653aca1b33aa402c504f3e6393a65` |
| pinned `scripts/qa_recovery.py` | `8cd277547dbeb00ca0ee3eb7c9de4a3c44900c72b1736d2657b2c577819ba7e2` |

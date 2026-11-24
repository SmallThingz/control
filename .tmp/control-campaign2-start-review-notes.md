# Campaign2 independent start review — 2026-11-24

Reviewed root `19f5704480499448bdf982d28c81045e5875b923`. Offline review only;
no phone/RD operation, build, production edit, cache deletion or campaign capture.
Root alone coordinates the wrapper agent and operates CM.

**Current disposition: new binding required after normal onboarding and fresh
geometry qualification; no performance dispatch yet.** Root reports fresh normal
QA439 installation at 18:19, UID **10716**, **empty data**, onboarding pending.
`final-673-new-install-floating-v1` failed BEFORE launch because actual rotation
changed from 1 during preflight. Preserve that output; no test capture occurred.
At 18:18 root had observed the QA package absent, test package/UID10710 remaining,
and IME attempt1's guard failure without launch. Retain both failures separately
from campaign2 slots; the cause of the preceding disappearance remains unknown.

Root's preceding 18:17 observation was landscape rotation 1, no IME/recording,
video foreground and two unrelated mini floats on the right. Root says the
qualified logical rectangle `[1020,80,2240,1910]` avoids their controls. Historical
portrait observations did **not** require a replacement by themselves. The new
installation/data state and later actual rotation change now require root's new
onboarding/geometry qualification and prospective binding. No blanket idle-phone
hold: admit the actual scoped
placement/use window. Unrelated foreground use is not automatically a failure;
actual focus/geometry/IME interference during the workload remains a failure.

## Findings root must enforce outside the current code

1. **Admission is a root contract, not a boolean the adapter validates.**
   `campaign2-binding/run_interface.py:189` saves any nonempty guard dict;
   `{"admitted":false}` still reaches probe/instrumentation/launch in a mocked
   execution. The guard must raise on failed installation, identity, recording,
   placement, fixture or exclusive-use checks. An empty `errors` array, exit 0,
   `known_exit` or consumed launch is orchestration only, not JUnit success.
2. **Start approval and receipt-to-slot binding are not analyzer checks.**
   `analyze_recordings.py:719` ignores `start_review`, `pre_capture_binding` and
   `planned_invocations`. `v3_runner` checks internally consistent reference
   fields, but does not compare the nonce/reference hash to `run-NN.json` or
   require nonce uniqueness across attempts. Root must verify the bound adapter
   and run-file hashes before import/dispatch, and join the armed, terminal and
   final receipts to that exact slot's nonce/reference after collection.
3. **Global order has a validation gap.** `analyze_recordings.py:774` checks each
   mode's order and adjacent pair sequences, but accepts the complete idle pair
   before active pairs and accepts sequences starting at 10. Root must enforce
   exact global slots 0–11 below, including IDs/mode/pair/role/raw path. Never
   infer proper chronology from a numeric analyzer comparison.
4. **Byte binding does not attest installation, provenance semantics or current
   geometry.** `bind.py` checks candidate hash/revision syntax and referenced
   bytes; it does not independently establish frozen source, signer, original
   symbol identity, actual fit or start authorization. Root must retain the
   final-673 provenance and accepted combined symbol review, including its
   missing original baseline compiled-configuration limitation. Exact candidate
   and observer identities below remain mandatory. No baseline native swap.

These are concrete wrapper/review obligations, not authority to alter the frozen
workload, production source, observer, numerical gates or retry policy. Existing
strict failure handling remains required even when a root check passes.

## Installation/material-change completion before start

- [ ] Bind root's new installation receipt for `app.smallthingz.control.uiqa.cloud`, user 0,
  APK path/hash, UID, data-directory/preference metadata and any owned process
  birth from root's existing scoped inspections. Old app UID10709, test UID10710
  and new app UID10716 are distinct. Root now reports empty data: do not claim
  preservation from the prior installation. Retain investigation/failed guards.
- [ ] Complete root's normal onboarding, then qualify the actual current floating
  geometry without rotating the phone or choosing a fallback during admission.
  Earlier final439 fit establishes only its recorded prior installation/state.
- [ ] Treat the new UID/empty data as an actual material condition change. Before
  any capture, retain a new
  supplement covering before/after installed identities, UID/data continuity or
  loss/unknowns, actual preparation, ordinary-flow/fit evidence, and root's
  comparability decision. Root now requires prospective binding02 carrying that
  supplement in its retained reviewed inputs/provenance; preserve binding01. Binder has no
  UID field, so a new directory alone proves nothing. The APK/source freeze is
  unchanged; no statistical result exists to transfer to this new state.
- [ ] Keep original preparation/declaration/protocol and all 12 slot IDs/order.
  Campaign2 has no executed slots; a prospective supplement is not a retry or
  permission to redesign it. If original fixture/state cannot be established
  within authorized preparation, hold and record the condition; do not clear
  data, invent continuity, backport behavior, or silently redefine the fixture.
- [ ] Preserve the earlier v8 contract collector's `passed:false` /
  `primary_samples_equal:false` with unknown cause. A later successful guard or
  IME run does not resolve that failure or prove continuous primary isolation.

## Complete the supplied start-review draft

`.tmp/control-campaign2-start-review-draft.json` is a populated **unauthorized
draft**, retaining binding01 separately and leaving the new binding unfilled.
Root copies it to a new final
`start-review.json`; do not overwrite this draft or a prior final review.

| Field | Root's concrete completion |
| --- | --- |
| `binding` | Hash new binding02's `binding.json` after onboarding/geometry qualification. Old binding01 is historical, not the selected start binding. |
| `final_predecessor_archive_review` | Existing `final-artifact-review/predecessor-review.json` is filled. Recheck its final campaign/archive identities. Keep baseline 85-cycle focus failure/2 drops and unmatched candidate 300 cycles/5 drops/configuration transition. No causal reclassification. |
| `app_observer_source_signer_and_material_change_review` | Draft binds these independent notes. Final review must also bind root's actual installation/data/material-change supplement when needed and the existing artifact receipts. Root endorses exact identities and remaining limitations. |
| `fresh_capture_window_admission` | Bind a real root receipt after new onboarding/fit and any IME attempt has terminated/reconciled: recording/IME state, current qualified tuple/placement/scale, no collision with unrelated controls, owned task state, exact installed artifacts, fixture readiness and scoped capture-use conditions. Do not assume @1 after the latest preflight rotation change. |
| `pair_independence_and_environment_evidence` | Bind actual device/boot identity, matched configuration/refresh/power/thermal evidence, existing reset/cooldown/preparation policy and actual waits. Declare gaps honestly; a separate manifest or fresh PID does not establish independence. No new temperature allowance or timing policy invented here. |
| `reviewed_by`, `recorded_utc`, `state`, `start_authorized` | Actual root reviewer/time and explicit decision before the first performance submission. Set authorization true only after the requirements are met. |
| `strict_v3_reporting_limitation_acknowledged` | True acknowledges outstanding identity/capture/qualification limitations; v3 parser support already exists. All acceptance and first-frame-proof flags stay false. |

Exact-artifact startup/normal-flow evidence is a precondition in the strict
README. Bind its actual scope for both apps; don't promote old-app IME/private
passes to final439/v8 or baseline/v8 execution. Keep the current IME attempt's
outcome separate. Fixture: completed onboarding, ordinary Home, ChatGPT selected,
empty QA ID/key, no draft/session UI, hidden IME, notification admission. The
performance test verifies it and fails rather than repairing it.

After root fills the final review, this **offline-only** command verifies the
required descriptors and exclusively registers start (no installs/launches):

```sh
cd /workspace/control
# Use the actual new binding path once root creates/reviews it.
export qa_binding=.tmp/control-performance-replacement-01/binding-common-v8-02
python3 -B - <<'PY'
import json, os, pathlib, sys
from datetime import datetime
root = pathlib.Path.cwd()
sys.path.insert(0, str(root/'docs/qa/20261124-control-app/performance/campaign2-binding'))
import bind
b = root/os.environ['qa_binding']
rpath = b/'start-review.json'
r = bind.read(rpath)
assert r['start_authorized'] is True
assert r['reviewed_by'] == 'Control/root'
assert datetime.fromisoformat(r['recorded_utc'].replace('Z', '+00:00')).tzinfo
assert r['strict_v3_reporting_limitation_acknowledged'] is True
assert all(r[k] is False for k in ('physical_performance_acceptance', 'whole_app_acceptance', 'first_frame_proof'))
for k in ('binding', 'final_predecessor_archive_review',
          'app_observer_source_signer_and_material_change_review',
          'fresh_capture_window_admission', 'pair_independence_and_environment_evidence'):
    bind.artifact(root, r[k])
c = bind.read(b/'campaign-bound.json')
assert c['attempts'] == [] and c['start_review'] is None
assert c['pre_capture_binding'] == r['binding'] == bind.reference(root, b/'binding.json')
assert r['candidate_source_freeze'] == c['builds']['candidate']['controlqa_source_revision'] == '67361ac238073f0810562f89a7963f65b5189846'
c.update(start_review=bind.reference(root, rpath), state='root_authorized_to_start')
out = root/'.tmp/control-performance-replacement-01'
targets = [out/'campaign-at-start.json', out/'campaign.json']
assert all(not p.exists() for p in targets)
for p in targets:
    with p.open('x') as f: f.write(json.dumps(c, indent=2)+'\n')
    print(bind.reference(root, p))
PY
```

The command verifies bytes/fields, not the truth of admission. Keep all partial
outputs on an error. Subsequent receipts use new cumulative `campaign-before-NN`
and `campaign-after-NN` versions, never rewrite the registered start snapshot.

## Root-only install and capture sequence

Both apps are the **same QA package**, code 36 and signer
`52e99e059ac6720c9e09ff33766dca5eb90d97cead0ffa3566c60f18c7d01654` in retained
audits. They replace one another; no coinstallation or production update.
Root has installed B fresh with empty data. After onboarding/qualification, use
root's existing data-preserving replacement path for the campaign arm swaps.
Do not add uninstall/clear/downgrade fallbacks.

| Sequence | Mode/pair | Required installed arm |
| --- | --- | --- |
| 00, 01 | active / 0 | A, B |
| 02, 03 | active / 1 | B, A |
| 04, 05 | active / 2 | A, B |
| 06, 07 | active / 3 | B, A |
| 08, 09 | active / 4 | A, B |
| 10, 11 | full / 0 | A, B |

A = baseline `eae025ec3b49f729c2c379504bb19eb20378b7980a0bb61c8dba72f796894c79`,
source `058abc651e8f94963518fcfb81737105f26b9cac`, library
`2ad480784da8e6a7724d1081d09b28a095fd9783`.
B = final `43960d5946cdb8fbf075b6f62ca3d0ebb3fa34d2e2a61f1dce95595416243628`,
source `67361ac238073f0810562f89a7963f65b5189846`, library
`b264272fba049b51ff157d997f3599c96a60fcba`.
Every slot uses observer `bf76b282748ace5f28b88cd596ad5b751209fe932db77121308736d45a6561cb`
from `3c81366aded68f7e79932c47a6b25445f1391db1`, perf-v2 selection/workload-v3,
`external-floating-fresh-v3`, and the single prebound geometry.

- [ ] Slot00 requires A even if B was previously installed. At same-arm boundaries
  (01→02, 03→04, 05→06, 07→08), reverify installation and use a fresh instrumented
  process; don't reuse the prior process. Reinstallation cadence/preparation must
  follow the reviewed policy, not be selected after outcomes. All swaps require
  target app + observer hashes/signers and actual UID/process-birth receipts.
- [ ] Append the intended attempt with actual ordinal/time and null unavailable
  artifacts **before submission**. Use one stable exclusive output parent and
  root's single-owner execution lock. `run_slot` only prevents replay in the same
  parent; another parent can replay the same ID. Never queue all slots blindly.
- [ ] Finish/reconcile IME and other owned collectors before a performance slot.
  Stage/hash first; guard and helper probe precede instrumentation. One local
  wrapper consumes the complete matching armed status and launches once within
  the runner's existing 15-second creation rendezvous. No remote tool roundtrip,
  screenshot, human confirmation or extra guard in that armed path.
- [ ] Retain/drain the entire stdout to a durable file; transport/UI truncation is
  not the transcript. Synchronous helper waits can stall pipe drainage; recorder
  close joins have no timeout. A stalled/unknown session is not permission to
  retry, relaunch, kill or advance. Root reconciles ownership/status first.
- [ ] Check storage **before** dispatch. Cloud free space was 76 MiB; the two
  predecessor raw transcripts total 12,664,516 bytes. Six such pairs alone are
  75,987,096 bytes, before exports/PNGs/gzip/partial files; this is not a size
  prediction or a sufficient storage plan. Retain evidence on an approved store
  without duplicate APK copies, cache deletion or lossy/truncated transfers.
- [ ] Retrieve every actual attempted transcript, retain failures/partials and
  verify length/hash. Parse `orchestration.json` plus JUnit/workload/runner/recorder
  results; nonzero orchestration errors or unknown terminal status require root
  reconciliation. No successful-arm retry or survivor-only selection. After a
  failure, preserve/review the whole attempted campaign before any replacement.

## Strict reporting and verification

Keep 100 completed cycles per case/arm, active AB/BA/AB/BA/AB then full AB with
600,000 ms idle per arm. Active CPU uses the already bound amendment: five
whole-invocation ratios per case, upper bound = maximum, coverage 31/32, ≤1.10.
Timed idle retains duration matching; its one pair cannot meet the CPU bound.
All frame, latency, PSS, exact work, configuration, JUnit and cleanup gates remain.
Any platform drop, queue/write/serialization loss, duplicate positive frame ID,
unsupported required metric or recorder failure stays disqualifying for strict
comparisons. Recorder queue capacity is 1024: never enlarge it, deduplicate frames,
trim setup losses or subtract observer CPU to rescue this campaign. No full-mode
prefix pooling or metric-eligibility waiver.

Run `retrieve.py` on each full raw transcript into a new owned directory, then
`python3 -B docs/qa/20261124-control-app/performance/analyze_recordings.py
<new-cumulative-manifest> --evidence-root /workspace/control`, saving stdout to a
new file and recording its exit code/input hash. Exit 1 = recorded failure/excess;
2 = invalid/insufficient (also expected for real data with outstanding proof);
0 = synthetic consistency only. No physical/IME/whole-app acceptance follows.

Offline validation on the reviewed source, with `TMPDIR` under owned `.tmp` and
bytecode disabled: **128 performance tests pass (34.714 s); 23 binding/wrapper
tests pass (0.277 s), both exit 0**. Six additional synthetic/mock probes
confirmed the v8 control and the admission/start/order/nonce gaps above, with
all physical acceptance flags false. No device execution occurred.

Binding01: **62 distinct directly referenced files hash-match; 12 interfaces
reconstruct exactly; 12 unique nonces; no planned raw path exists** at review.
These are preservation/construction checks, not recursive provenance attestation.

| Reviewed input | SHA-256 |
| --- | --- |
| binding01 `binding.json` | `a0cdb43ae5adfa782657357a5d9bed06a0b0f966d2096737a1dab647daaec4e3` |
| binding01 `campaign-bound.json` | `b7e484640d25659ccfafb04221be34ba3f0e729d3e7fd68c7de4e44fdd3c9b6c` |
| binding01 `binding-input.json` | `2f01c22656610a50f0af5e240b53e9dc650221dcb5949acc99cb1bef1857cd7c` |
| `bind.py` | `71833f2b5e2a7ac8ae1734f7117c993bf3b02d2c9fbffe9cee76868db4d3c52d` |
| source and bound `run_interface.py` | `d1c6ed02e61eaafb25c85a634abe4dc7ee4653aca1b33aa402c504f3e6393a65` |
| `analyze_recordings.py` | `4a285396bd786538d8584e4cf05074602807aa4dbeb5da36d174c9c47ad92e92` |
| `analyze.py` | `9d798ee95e3f42ba11f73a49899861149af24fa085a4fac55dacb649ffa995ae` |

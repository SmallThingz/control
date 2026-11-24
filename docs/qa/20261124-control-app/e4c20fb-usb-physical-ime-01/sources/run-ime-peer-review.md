# USB physical IME driver: final independent source review

Date: 2026-11-24. Status: **SOURCE REVIEW CLEAR within the scope below**.
All reported driver source findings are closed at this exact revision. This is
not test, artifact-freeze, device, IME, performance or production acceptance.

## Exact reviewed inputs

- Driver: `/workspace/control/.tmp/control-usb-physical/run_ime.py`
  SHA256 `10197bb97a55c608bade4c76a2e4e6e39998065ab9ad2c99f58a47192160ac90`.
- Existing engine: `.tmp/control-usb-e4/usb_stage_install.py`
  SHA256 `f6f85f45fe94c493c2634990c8f60b4331051532acd99c1421e4c8607eb542e6`.
- Existing reader: `.tmp/control-usb-e4/launch-floating-usb-v1.py`
  SHA256 `6ef7fbb57aef5e5f12dca093005f137ab4c248c79f94f6c5227021c8c8e1dc71`.
- Adapter: `docs/qa/20261124-control-app/performance/campaign2-binding/run_interface.py`
  SHA256 `f07dfda6c5a4a8818d23d78dd5f72c4a27df266fef8dfcfcdd7451e4aecdadad`.

All four local hashes were independently rechecked when packaging this record.
The driver validates module bytes before executing those same bytes. It uses
the adapter's `ArmedLaunch` and `strict_json`; it does not call the old CM
geometry constructor or `run_slot`.

## Findings and closure

1. **Transport reselection — CLOSED.** Original `164dd053...` constructed a new
   engine ADB client inside each helper dispatch. Final lines 102–111 bind one
   dispatch client to the admitted transport and reuse it for probe, launch and
   instrumentation. The unchanged engine rechecks inventory and selects the
   same transport ID on every channel. Both observation clients must also match
   the admission; no reconnect or serial fallback is added.

2. **Reader/engine transport representation mismatch — CLOSED.** Intermediate
   `cf7e0063...` and `3d401381...` compared reader `usb:3-2` against engine `3-2`
   directly. Final lines 56–58 require exactly three admission keys, the exact
   device serial and USB location, and an integer transport ID (not boolean).
   Only the expected reader USB prefix is adapted; serial and transport-ID
   equality remain exact. Engine comparisons retain the original schema.

3. **Unknown task inventory treated as QA absence — CLOSED.** Final lines 60–62
   require recognized activity/recents headers and reject exact QA references
   across activities, recents, windows and input before relying on projections.
   Blank activity/recents output and unparsed exact-QA references no longer pass
   the originally reported absence path. Existing reader diagnostic rejection
   and complete process/instrumentation checks remain in force.

4. **Declared-only rotation/density and nested configuration ambiguity — CLOSED.**
   Final lines 63–66 select display 0, require exactly one two-space root
   `overrideConfig`, then require rotation 0 and density 421 from that same
   configuration. The six-space TaskDisplayArea configuration is excluded.
   Missing, multiple or differently formatted root configurations hold; no
   fallback or forced device configuration is introduced.

## Reviewed behavior and limits

The profile fixes `external-floating-fresh-v4`, content 1000x1600, density 421,
rotation 0, display 0 and launch rectangle [40,300,1040,1900]. It names the exact
physical IME test/runner. Target identity remains f233 / e4 / e17; observer and
helper hashes are supplied by the separately reviewed final profile. Installed
observer identity and staged helper hash are checked before execution.

Arming checks bind target/observer hashes, selection, source markers, geometry,
nonce and selected IME. Dispatch is consumed before the single launch callback;
failure does not permit another launch. Frozen shell handling requires a terminal
packet and clean EOF. The driver adds no install, retry, task cleanup, permission
grant, forced rotation, root invocation or workload timeout.

The host admission includes upstream audit/symbol-proof approvals; this driver
does not independently parse those proofs. Observation and preservation evidence
are point samples, not continuous isolation. A shell exit or driver return code
is not a JUnit/IME verdict. `runtime_acceptance` remains pending root review and
`physical_performance_acceptance` is false. Root must review complete transcripts
and after/after-held evidence; an after observation failure is retained separately.

## Open qualification items

- **Kuhn's focused mock integration tests remain critical and pending for this
  review record.** No new tests or reruns were performed by this reviewer. This
  source closure does not predict or substitute for their results.
- **Final candidate/helper/profile freeze is pending.** The reported helper build
  SHA `8ad24562bf0d4c66a221744b9f6670f56003989783ff20ec0bc580cf32401284`
  is an upstream report, not independent binary verification or staging evidence.
  No final observer hash or populated admission is accepted by this record.
- New observer provenance must bind source
  `dd3080a48a7a317eb1b7935ba13021ab46a8fe1a`; target source remains
  `e4c20fbc9f47c9e24ac130fb42bb85cf97798ed9`, library
  `e17bec64e38a2d4f1758f993dc1199a57b321a1a`. Final audit/binding deltas require
  their assigned peer review; do not relabel the observer audit as target e4.
- Root reports a 21:50 read-only actual parser compatibility probe passing the
  inventory, exact-QA absence, root 421dpi/rotation0 and instrumentation checks.
  This is explicitly upstream-reported compatibility, not a device call by this
  reviewer, a mock-suite result or launch/runtime evidence.
- Actual staging, probe, fresh admission, one authorized invocation and complete
  runtime reconciliation remain root-owned gates. No device action was taken.

No reported source blocker remains at the exact driver hash above. Any later
driver or pinned-input change requires an appropriately bounded delta review.

## Companion review and preservation

The completed FrameMetrics API36/SDK37 source review is
`.tmp/control-usb-physical/frame-metrics-api36-review.md`, SHA256
`7e2d4fb50e66b88e3afdbae84c7d20d8ccdf0aca9fff0e769a82e8d9b3b59f18`.
It found no metric-ID/getter/callback-copy defect; old duplicate/deadline-conflict
failures remain unresolved and failed under unchanged acceptance gates.

Only this review record was written for this final packaging request. Driver,
helpers, app/observer sources and original failures were not changed. No builds,
new tests, test reruns, device calls or commit were performed by this reviewer.
Root owns serialization/archival of these records as source qualification evidence.

# Analysis of v2/v3 recorder exports

This is the offline path for the already declared [physical workload v2](PHYSICAL_WORKLOAD.md).
Root's pre-capture [active CPU amendment](ACTIVE_CPU_INTERPRETATION.md) changes
only the active CPU estimator and its duration-matching interpretation when
explicitly hash-bound in the campaign. No capture mode, cohort, sample count or
other gate changes; the CPU numeric limit remains 1.10.
No physical performance data was available when this adapter was authored.
Its tests fabricate clearly marked records inside temporary directories only;
those are parser/arithmetic tests, never device evidence.

The strict adapter now dispatches explicitly on `control-physical-workload-v2`
and `control-physical-workload-v3`; the campaign schema stays v2. Existing v2
captures retain their environment checks and need no new fields. V3 consumes
the fields emitted by the common-v7 observer from source
`7bab758f27b391598d775cc8bee8c25c12b58bca`. Its collector is byte-identical to
the earlier common-v3 collector (`1a48573b8f0c51318f9b4f3cceeb53e382780e9c160e81525811232322cc851e`);
block labels, action counts and raw-record format are unchanged. No actual v3
performance capture was available for this adapter extension; v7 IME receipts
are not performance workload evidence.

Common-v8 retains workload-v3 and uses the distinct floating reference contract
`external-floating-fresh-v3`, adding the exact 1220x1830@1 tuple. Old
`external-floating-fresh-v2` evidence remains restricted to @0/@3. A newly bound
campaign records `floating_window_contract`; receipts must match it and every
cohort must use one reference version and the same observer APK in both arms.
This is a prospective observer transition, not relabeling of v7 receipts.

## Why a separate raw-record adapter is necessary

`analyze.py` implements the broader `control-performance-v1` qualification schema.
It requires fields the frozen `ControlPerfMetrics`/`ControlPhysicalPerfTest` v2
cannot establish: actual floating mode, temperature band, full environment
coverage, independent-pair proof, resources/retired owners and presentation
correlation. It also evaluates CPU for steady/idle kinds, not the three fixed-work
active cases. Relabeling the active cases as steady rendering, supplying zero
FD/retired-owner counts, calling semantic callbacks presentations, or filling
missing configuration with plausible defaults would be false conversion.

`analyze_recordings.py` therefore consumes the actual raw format directly. It
imports the existing strict JSON parser, nearest-rank percentile and exact-binomial
CPU bound from `analyze.py`, and applies the same declared numerical comparisons.
It emits **observed-budget comparisons**, always with `qualification=insufficient`.
It does not manufacture a fully populated `control-performance-v1` capture.
Use the original full analyzer only after separately obtaining the proof its
schema requires; there is no automatic promotion between the reports.

## Inputs and identity binding

First preserve each complete, plain-text `am instrument -w -r` receipt, including
all export chunks and final JUnit/runner results. A tool's truncated display or
CM JSON wrapper is not that receipt. If archived as gzip, root can unpack a copy
to a new owned file; the scripts expect the original plain instrumentation text.
Run the existing bounded retriever for **each attempt**, even if the test failed:

```sh
python3 docs/qa/20261124-control-app/performance/retrieve.py \
  /owned/evidence/active-0-baseline.txt /owned/evidence/extracted
```

Record the new directory printed by `retrieve.py`. Keep `retrieval.json`, raw
files, gzip copies and any `.part` files, plus the original instrumentation
receipt. A failed retrieval's exit status is not authority to delete anything.
No script here performs device calls, builds, subprocesses, cleanup, or network
access. The analyzer reads only explicitly listed regular files below the
supplied evidence root, rejects path traversal/symlinks, and writes JSON to stdout.

Create a campaign manifest under root's owned evidence area, with these fields:

| Field | Required content |
| --- | --- |
| `schema` | `control-perf-campaign-v2` |
| `data_kind` | `android_capture` for actual captures; tests use `synthetic_test` in manifest **and** workload proof |
| `protocol.workload_document` | `{ "path": "relative/path", "sha256": "full SHA-256" }` for the preregistered `PHYSICAL_WORKLOAD.md` bytes |
| `protocol.collector_source` | The same artifact object for the frozen `ControlPerfMetrics.java` bytes used by both arms |
| `protocol.active_cpu_interpretation` | Required to activate CPU-ms/completed-cycle: the artifact object for the exact approved `ACTIVE_CPU_INTERPRETATION.md` bytes. Omit to retain legacy CPU-rate/one-T behavior. |
| `builds.baseline`, `builds.candidate` | Each has the four identity fields below and a `receipt` artifact object |
| `attempts` | Every attempted invocation, including incomplete and failed attempts; fields below |
| `intended_geometry` | Required for workload-v3: the prospectively bound `WIDTHxHEIGHT@ROTATION` value, matching workload, terminal receipt, geometry admission and floating reference. |

The approved amendment SHA-256 is
`dd98f7f5c6634f53de2e3b6c9e4ba165c0fa41a84ffc2a794b83c1d1c93286c3`.
The analyzer pins that digest and the original workload/collector digests stated
inside the amendment. A supplied but wrong, missing, symlinked or hash-mismatched
artifact is invalid; it never silently enables or falls back to a different rule.
No arbitrary string switch selects an estimator. The existing campaign schema
remains `control-perf-campaign-v2` with this explicit optional protocol artifact;
the report's `cpu_interpretation` identifies the selected metric, amendment and
activation path. Keep the original document and collector bindings alongside it.

Root approved this amendment on 2026-11-24 before any actual app performance
capture (reported count zero); its recording time is 13:35:06 UTC. Archive the
registered manifest and amendment before the first run. Do not attach it after
capture to change an old result. The analyzer verifies bytes, not registration
chronology, and reports that limitation explicitly. Existing manifests are never
rewritten, auto-amended or retroactively marked as registered.

Build identity keys exactly match the workload output:
`controlqa_app_sha256`, `controlqa_test_sha256` (64 lowercase hex),
`controlqa_source_revision`, `controlqa_library_revision` (40 lowercase hex).
Use actual audited values, never abbreviated labels such as `34dd` or `058`.
The source revision is an **operator label**, not cryptographic proof of APK
contents. The hash-bound build receipt must independently bind app and test APKs
to their distinct immutable source inventories, library/native inputs, adaptation,
signer, shrink/variant configuration and actual normal-flow receipts. An immutable
test-source inventory and an app commit are not interchangeable identities.

The analyzer verifies the supplied receipt file hashes and exact agreement of
build identity across each workload and original exporter terminal receipt.
It cannot attest that a receipt's claims are true. Root retains that source,
signer, device and normal-flow audit; this script does not replace it. APK hashes
are **not hardcoded**. A later physical-test rebuild must use its own frozen
identity; changing the one expected role hash does not silently validate older
captures against the new build. Do not mix test APK versions within an arm.
V3 additionally requires the same observer APK in both arms and rejects mixed
v2/v3 cohorts. Floating-reference nonces identify individual invocations; they
are not required to match across arms.

Each attempt object has this shape (replace all placeholder values with actual
identities and paths; this schematic is not measurement evidence):

```json
{
  "id": "active-0-baseline-attempt-1",
  "sequence": 0,
  "mode": "perf-active",
  "pair_index": 0,
  "role": "baseline",
  "transcript": {"path": "active-0-baseline.txt", "sha256": "<actual 64 hex>"},
  "retrieval": {"path": "extracted/control-perf-export-EXACT/retrieval.json", "sha256": "<actual 64 hex>"},
  "failures": []
}
```

`sequence` is the actual chronological attempt ordinal, starting at zero; do not
renumber successful survivors. `id` and `sequence` must be unique. `failures`
contains root's known failure dispositions, including process death or an
interruption that prevented exporter output. Use `null` for unavailable artifact
objects: the attempt stays in the output as insufficient. Do not substitute a
different run's files to fill a missing artifact. Bound files from a completed
export remain inspectable even if later statuses/JUnit completion are truncated.

The fixed intended slots are:

| Mode | Pair index | Required adjacent arm order |
| --- | --- | --- |
| `perf-active` | 0 | baseline, candidate |
| `perf-active` | 1 | candidate, baseline |
| `perf-active` | 2 | baseline, candidate |
| `perf-active` | 3 | candidate, baseline |
| `perf-active` | 4 | baseline, candidate |
| `perf-record` | 0 | baseline, candidate |

There are five active pairs and one separate full-mode pair. Missing or duplicated
slots block pooled comparisons for that cohort. Retries remain separate attempts
with the same intended slot and a new sequence; the analyzer never chooses one
automatically. Root must preserve and review the entire failed campaign before a
separately declared replacement campaign. No success-only filtering is built in.
The full-mode active prefixes stay in each attempt's block statistics but are
never pooled into or substituted for the five active pairs.

## Invocation and report interpretation

```sh
python3 docs/qa/20261124-control-app/performance/analyze_recordings.py \
  /owned/evidence/campaign.json --evidence-root /owned/evidence
```

Preserve stdout as a new report together with the manifest; the report includes
the manifest SHA-256. Exit codes: **1** means a recorded failure/non-success
test status or an observed numerical excess; **2** means invalid/insufficient
evidence (including all real captures without the outstanding full qualification
proofs); **0** is reserved for complete synthetic-test consistency results.
`physical_performance_acceptance`, `real_ime_acceptance` and
`whole_app_acceptance` are always false. No invocation yields a whole-task verdict.

Checks include:

- Bind the retriever's raw file digests/lengths to the original exporter receipts
  and hash the files again. Preserve terminal failure classes, workload failures,
  recorder errors, negative test status codes and operator failure entries even
  when corresponding comparisons cannot be evaluated. Require final `OK (2 tests)`,
  owned-task cleanup, unchanged selected IME and one owned Activity for completeness.
- Check mode/idle disposition and the exact **301** active or **302 + periodic
  idle sample** total; active events require all 100 matching action/draw-state
  pairs in each named category. Settled cycle samples must retain exact labels
  and order. Do not invent missing ends or samples.
- For v3, require workload/functional completion and recorder/task closure in
  both proof and terminal receipt. Bind the final runner's exact performance
  selection/contract, verified identities, launch scope and floating reference;
  require a completed launch contract, zero rejected creations, a valid owned
  task ID and the raw process UID matching the runner UID. Reference size,
  density, rotation and display must match the admitted Window configuration.
  The `external-floating-fresh-v2` reference retains its existing source-defined
  tuples: width 1220, density 464, and either height 1952/rotation 0 or height
  1830/rotation 3, on display 0. `external-floating-fresh-v3` adds exactly height
  1830/rotation 1 with the same width, density and display; cross-profile size,
  rotation, version or density substitutions still fail.
- Retain all v3 setup environment rows. Select measured configuration starting
  at the unique `geometry_admitted` row, whose timestamp precedes `admitted_ns`
  in the producer. Admission may occur during fixture setup. Every active block
  must start at or after `admitted_ns`; every numbered cycle sample must lie
  inside its own block, in order, and `before_cleanup` must follow all blocks.
  Join each cycle sample to raw records: after that cycle's draw-state markers,
  before its snapshot and next cycle's actions. Full mode also requires all
  declared `idle_1..N` environment samples, ordered inside the idle block,
  between the previous and corresponding snapshots; active mode has none.
  The terminal idle disposition must match the workload proof.
  Require exact post-admission configuration/rotation, focus, interactive state,
  thermal NONE, hidden IME, display 0 valid/on and a live Activity. Missing or
  duplicate cycle/cleanup samples block comparisons. Existing thermal and
  interactive checks still cover setup rows.
- The recorded admission draw/frame opportunities are geometry evidence only.
  Root's manual observed Home fit remains the geometry qualification basis;
  this adapter adds no harness capture barrier or first-frame proof requirement.
  Presentation qualification remains insufficient. There is no metric-specific
  recorder-close/platform-drop waiver in this strict adapter: all losses,
  failures, JUnit completion and final cleanup gates still apply.
- Match raw and summary process identity, CPU boundaries and record counts;
  reject counter resets, duplicate frame IDs, unknown Window/run owners, queue
  loss, platform drops and unsupported required metrics. Delayed frame callbacks
  are associated by their actual recorded run/intended-vsync timestamps. Callback
  arrival order is not substituted for vsync order. Unattributed frames are counted.
- Preserve actual snapshot request **and sample interval**; comparisons use the
  actual PSS/heap samples, not invented times. Per-attempt PSS peaks, final-20
  medians and last-20 minus prior-20 deltas are reported. No forced GC, resource
  counts or lifetime witnesses are inferred.
- Require matched recorded mode/Hz/Window geometry/insets/density/font/locale/
  UI mode, public thermal status NONE, interactive state, OS/API, and optional
  Window-image outcomes/allocation policy. Distinct process births are checked
  across repeated captures; UID must remain stable within an arm. A fingerprint
  is not a unique device/boot ID. Root still binds actual device/boot identity.

The observed comparisons reuse these declared limits:

| Observable | Comparison and remaining limit |
| --- | --- |
| Non-first-draw FrameMetrics | Nearest-rank overrun p95 ≤0 and p99 ≤T; missed fraction ≤baseline+0.01. T=1000/reported Hz with stable matched recorded configuration. Require ≥100 eligible frames in every active block; first-draw exclusions remain counted. Panel/compositor qualification is still missing. |
| Each action category | Candidate p95 increase ≤max(2T, 10% baseline p95), keeping navigation directions, edit fields/Undo and theme select/Undo separate. This is **logical draw-state proxy** latency, not presented interaction feedback. |
| Legacy active / timed CPU | Without the amendment, active blocks retain CPU-ms/wall-second and one-T matching; timed steady/idle retains those rules with or without it. Same exact-binomial upper bound ≤1.10 at five pairs, maximum with coverage 31/32. Zero baseline is insufficient. Polling ticks/correlated cases do not increase n. |
| Amended active main-process CPU | With the bound amendment, five paired **CPU-ms/completed-cycle** ratios per case, each arm exactly 100 cycles. Same exact-binomial upper bound ≤1.10, coverage 31/32 at n=5. No active duration-equality requirement. CPU-rate ratios remain descriptive; zero baseline is insufficient. |
| Fixed-work diagnostics | Actual completed cycles/actions, block CPU-ms and wall seconds, amortized CPU/action, CPU/cycle, wall-ms/cycle and cycles/second. CPU/cycle is evaluated only by the explicit amended gate above; no additional CPU/action or elapsed-time-ratio gate is introduced. |
| Sampled PSS | Every matched pair's sampled peak and final-20 median ≤110% baseline. Late deltas are descriptive only. No plateau or retired-owner pass without preregistered calibration and actual resource/lifetime witnesses. |
| One full-mode idle pair | Keep the real ten-minute duration, CPU rates and sampled-memory comparison. One pair has no five-pair CPU bound, no AB/BA counterbalance, and no transport-connectedness proof. |

## Duration-rule provenance and fixed-work diagnostics

The original sources do **not unambiguously specify one-T duration equality for
active fixed-work captures**. The precise distinction, reviewed before any actual
performance capture, is:

1. [README.md](README.md), CPU budget row (line 88), specifies the upper-confidence
   bound on paired CPU-ms/wall-second ratios. It does not state a one-T duration
   tolerance. Its steady-render row separately prescribes five 20-second blocks.
2. [FORMAT.md](FORMAT.md), configuration/cadence row (line 100), broadly states:
   "CPU block durations must match within one T" to prevent idle padding. That
   sentence does not explicitly distinguish fixed-duration and fixed-work CPU.
3. The original [analyze.py](analyze.py) duration check (lines 460–464) is guarded
   by `kind == "steady" or kind.startswith("idle_")`. Its CPU estimator has the
   same kind restriction. It does not enforce that tolerance for interactions
   and cannot directly evaluate this new active CPU cohort.
4. [PHYSICAL_WORKLOAD.md](PHYSICAL_WORKLOAD.md), lines 55–64, explicitly adopts
   the CPU-rate budget for each active block and lists "duration/configuration/
   refresh/thermal matching". It does **not** explicitly repeat one T for fixed
   work, and distinguishes these captures from timed steady-render blocks.
5. This adapter's initial `4f38661` implementation extended the broad FORMAT rule
   to active blocks conservatively. That extension was an **interpretation**, not
   an explicit new root-approved active tolerance. The earlier paragraph in this
   guide described its provenance too categorically; this section corrects that.

Root subsequently approved the [pre-capture amendment](ACTIVE_CPU_INTERPRETATION.md),
while actual app performance capture count remained zero. **With its exact
protocol binding**, active `cpu.metric` is `cpu_ms_per_completed_cycle`, with
the 1.10 ≥95% upper-bound criterion and no duration-equality test. `cpu_rate_descriptive`
retains actual rates, paired ratios, descriptive bound and actual duration deltas;
it has no active acceptance gate. `fixed_work_descriptive` retains independent
elapsed-time ratios. No duration is padded, equalized, trimmed or substituted.

**Without the amendment artifact**, the original adapter behavior remains:
`cpu.metric` is `cpu_ms_per_wall_second` and a duration mismatch beyond one T is
insufficient. `duration_rule_origin` identifies this legacy active extension.
Timed steady/idle duration matching is unaffected; the one full-mode idle pair
still lacks the five pairs needed for its CPU bound.

`fixed_work` (per attempt/block) and `fixed_work_descriptive` (paired) output
provide work counts and cost/time observations independently of duration equality.
The approved active CPU gate separately rechecks exact work and recomputes CPU
cost from the raw block delta divided by 100, rather than trusting cached ratios.
Each active block has 100 cycles, but their action counts differ:

| Block | Cycle definition | Completed actions at full work |
| --- | --- | --- |
| Navigation | Settings then Home | 200 |
| Settings edit | ID edit, key edit, Undo | 300 |
| Theme draft | Select alternative, Undo | 200 |

These are 300 cycles / 700 actions across an invocation, but the analyzer never
pools their CPU cost into one heterogeneous operation denominator. Actual cycle
completion requires every expected action/draw-state pair in that numbered
cycle. It also reports started actions, completed actions by category and exact
work agreement. Partial work stays visible; **no CPU-per-operation denominator
is emitted for a partially completed block**, whose CPU may include a failed
operation. Mismatched work or capture/configuration issues block eligible pooled
comparisons. Under the amendment, unequal/incomplete observed work has
`cpu.eligibility_status=fail` and no numeric cost bound, preserving the distinction
between failed work eligibility and an observed CPU-cost excess. Missing pairs,
configuration/proof or a positive baseline leave cost eligibility insufficient.

CPU/cycle and CPU/action are **amortized whole-block** costs, including observer,
scroll, settling and sampling work. They do not attribute CPU to individual edit,
Undo or navigation actions. Existing action latency categories remain separate.
No extra independent sample is inferred from 100 cycles: there are still five
whole-invocation pairs per case.

For equal completed work N, let C be whole-block CPU-ms and W wall seconds. The
CPU-rate ratio is `(C_candidate / C_baseline) × (W_baseline / W_candidate)`, while
the CPU/cycle ratio is `C_candidate / C_baseline`. Thus completing the same work
faster with unchanged CPU raises the CPU-rate ratio; a slower completion can lower
it without saving CPU. Wall time is a fixed-work outcome, so report it alongside
cost rather than forcing equality. This algebra is not device measurement data.

Root's explicit decision adopts that CPU/cycle interpretation and preserves the
1.10 numeric bound, all pair/count/configuration/failure policies and observer
limitations. The exact approval, formula, scope and temporal restriction are
recorded in the immutable amendment rather than editing the frozen workload or
Android harness. A numerical `within` result still carries
`qualification=insufficient`; it is not physical or whole-app acceptance.

## Concrete outstanding capture coverage

The raw recorder lacks Celsius temperature-band samples, continuous/boundary
environment coverage at the original fixed cadence, proof of the intended
floating mode, animation-scale/device-boot identity and external process scope.
Active PSS is sampled once per completed cycle, not at a fixed wall-time cadence;
sampled peaks cannot establish allocator/instantaneous peaks. PixelCopy allocations
and observer work require matched overhead/noise calibration.

`draw_state` can observe state newer than the preceding draw. There are no actual
presented-frame endpoints or opportunities, no true cold/warm startup cohort,
no retirement witnesses/FD/thread inventory, and no steady-render/connected-idle
workload. Root's separately declared `am start -W`/matched `Displayed` TTID receipts
remain a distinct launch metric; they must not be substituted into the recorder's
instrumented-launch or ready-Home presentation fields. This adapter does not parse
or invent those external TTID measurements.

Decisive additions remain root-owned public environment/identity and lifetime
evidence, plus compositor FrameTimeline correlation to the actual semantic frame.
Until then, measured numerical excesses remain actionable findings and numerical
values within budget remain narrow observations, never a production-readiness pass.

Offline verification (no Gradle/device commands):

```sh
PYTHONDONTWRITEBYTECODE=1 python3 -m unittest discover \
  -s docs/qa/20261124-control-app/performance -p 'test_*.py' -v
```

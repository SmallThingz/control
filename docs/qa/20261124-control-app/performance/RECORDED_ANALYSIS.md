# Analysis of actual v2 recorder exports

This is the offline path for the already declared [physical workload v2](PHYSICAL_WORKLOAD.md).
It changes no capture mode, cohort, sample count, estimator or numerical budget.
No physical performance data was available when this adapter was authored.
Its tests fabricate clearly marked records inside temporary directories only;
those are parser/arithmetic tests, never device evidence.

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
| `builds.baseline`, `builds.candidate` | Each has the four identity fields below and a `receipt` artifact object |
| `attempts` | Every attempted invocation, including incomplete and failed attempts; fields below |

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
- Check v2 mode/idle disposition and the exact **301** active or **302 + periodic
  idle sample** total; active events require all 100 matching action/draw-state
  pairs in each named category. Settled cycle samples must retain exact labels
  and order. Do not invent missing ends or samples.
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
| Main-process CPU | Five separate paired block ratios of CPU-ms/wall-second; same exact-binomial ≥95% upper bound ≤1.10. At five pairs it is the maximum, coverage 31/32. Zero baseline is insufficient. Each block is analyzed separately; polling ticks/correlated cases do not increase n. |
| Fixed-work CPU and time, descriptive only | Actual completed cycles/actions, whole-block CPU-ms, wall seconds, CPU-ms/cycle, CPU-ms/action, wall-ms/cycle and cycles/second; paired CPU/cycle and wall/cycle ratios. No new acceptance limit, confidence gate or substitution for the declared CPU-rate gate. |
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

The existing adapter gate is **unchanged pending root review**: it still reports
CPU-rate acceptance as insufficient when paired block durations differ by more
than one T. Its `duration_rule_origin` now names the active extension explicitly.
No duration is padded, equalized, trimmed or substituted. The existing rate
ratio, numerical bound, actual durations and mismatch remain in the output.

New `fixed_work` (per attempt/block) and `fixed_work_descriptive` (paired) output
provide useful **ungated** comparisons independently of that duration check.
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
operation. Mismatched work or capture/configuration issues block paired ratios.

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

For **root's pre-capture protocol review**, a coherent future rule would use
CPU/cycle as the active cost estimator, leave actual elapsed time as a separate
outcome (alongside the existing per-action latency gate), and reserve one-T window
matching for timed steady/idle measurements. Reusing the 1.10 upper-bound budget
for the new estimator would still be a protocol decision, not an automatic
conversion. **No such gate change is implemented or claimed approved here.**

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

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
| Sampled PSS | Every matched pair's sampled peak and final-20 median ≤110% baseline. Late deltas are descriptive only. No plateau or retired-owner pass without preregistered calibration and actual resource/lifetime witnesses. |
| One full-mode idle pair | Keep the real ten-minute duration, CPU rates and sampled-memory comparison. One pair has no five-pair CPU bound, no AB/BA counterbalance, and no transport-connectedness proof. |

**Duration mismatch remains material:** the original CPU matching rule permits
at most one refresh period between paired windows. Fixed 100-cycle UI blocks can
take different times. The report retains rates/ratios and the numeric bound but
marks the CPU comparison insufficient when this rule fails. It never pads with
idle, changes the denominator to completed cycles, trims slow intervals, or
relaxes the gate after seeing data. A different timed workload would need a
separate pre-capture decision, outside this adapter's authority.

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

# Prospective v3 metric eligibility

Declared 2026-11-24 after the two failed original B264 campaign attempts, before
any v3 capture. Amendment ID: `control-metric-eligibility-v1`. This is a new
observer/campaign declaration, not a reclassification of those attempts. Preserve
their original manifests, strict reports, transcripts and hashes, including the
unmatched candidate diagnostic. Do not pool them into a new cohort.

The original [v2 workload](PHYSICAL_WORKLOAD.md) and
[active CPU interpretation](ACTIVE_CPU_INTERPRETATION.md) remain immutable.
Five active pairs retain order AB, BA, AB, BA, AB; the separate full-mode pair
retains order AB and ten-minute idle per arm. Each active case still has exactly
100 cycles. The CPU upper >=95% paired ratio budget remains 1.10 on CPU-ms per
completed cycle; wall duration and CPU rate remain independent descriptive
outcomes. One-refresh duration matching still applies to timed steady/idle
comparisons, not fixed-work active cases. No frame, latency or memory budget changes.

## Source freeze and root invocation

Bind these exact bytes in the new campaign's `protocol`, using the existing
`{path, sha256}` objects relative to its evidence root:

| Protocol key | Artifact | SHA-256 |
| --- | --- | --- |
| `workload_document` | PHYSICAL_WORKLOAD.md | `73fca8dfc6718641a88d6fed2d435c0d4b9119ab64dc9fd3f93fad6b5e723bc4` |
| `active_cpu_interpretation` | ACTIVE_CPU_INTERPRETATION.md | `dd98f7f5c6634f53de2e3b6c9e4ba165c0fa41a84ffc2a794b83c1d1c93286c3` |
| `collector_source` | ControlPerfMetrics.java (unchanged) | `1a48573b8f0c51318f9b4f3cceeb53e382780e9c160e81525811232322cc851e` |
| `physical_workload_source` | ControlPhysicalPerfTest.java | `f2b48d1f107b6523aabfaad9096222c96394e732fe09141245fce9803837179a` |
| `physical_contract_source` | ControlPhysicalContract.java | `c08a094fdf92d837a14e30a2ac6d6ec03e7c35ae3c879842712520166ff1b536` |
| `metric_specific_eligibility` | This document | Compute from these committed bytes; pinned in analyze_metric_eligibility.py. |

Keep campaign schema `control-perf-campaign-v2`, and declare `intended_geometry`
before starting. Its value must be the actual intended Window/decor width and
height in pixels plus Android Surface rotation enum, e.g. `1220x2712@0` only if
that is the independently observed intended configuration. This is not a request
to change orientation or window policy. Root binds actual newly built app,
library, common test APK, source inventory and signing/audit receipts; the next
candidate source is not assumed to be B264. Both arms require the identical test
APK and source-bound observer, with baseline compatibility separately checked.

The exact performance invocation keeps its existing class and mode, changes
`controlqa_contract` to `control-physical-perf-v2`, and adds the ninth string
argument `controlqa_geometry` with that same declared value. `ime-smoke` retains
its original eight arguments and contract. No arbitrary duration/filter is added.
The new workload receipt is `control-physical-workload-v3`; retrieval/export names
and raw recorder schema remain unchanged. Root alone builds and operates it.

Geometry admission observes the existing Settings/Home fixture draws, then two
distinct Choreographer opportunities with matching bounds, decor, insets, display
mode, refresh and configuration and no pending decor layout. It neither forces a
draw nor sleeps to assert stability. Setup transitions remain in raw evidence.
After admission, each owned-input check also requires unchanged geometry; the
analyzer checks the admission and every cycle's environment. Focus guards remain
strict. These are layout/frame-opportunity witnesses, not compositor presentation
proof. The existing per-condition synchronization limit remains; no overall
watchdog, wake lock, display or input-policy change is introduced.

## Separate evidence eligibility, unchanged failure status

`functional_work_complete` records completion before recorder close, separately
from strict `workload_complete`. Strict no-loss close and JUnit assertions remain
unchanged. A dropped callback report still fails the test and stays in its report.

The new read-only analyzer allows CPU/PSS observations despite **only** an isolated
`recorder_close` IOException caused by positive platform report drops when all
functional work, exact markers/snapshot counts, CPU boundaries, identity, owned
cleanup, unchanged IME, drained/synced files and paired configuration checks pass.
Any copy/queue/write/serialization/snapshot error, incomplete work, focus/config
change or additional failure blocks that eligibility. Every callback and its
drop count remains archived; no later deadline or arbitrary subset is selected.
The same observer's CPU includes its callback processing, node traversals,
environment checks, settling and memory sampling. Different callback-loss burden
is visible and still requires observer calibration, not an app-only CPU claim.

For five exact matched active pairs the analyzer reports the unchanged cost bound,
wall/cycle ratios, CPU rate and each pair's sampled peak and last-20 median PSS
ratios (1.10 limit). It never declares whole-app/physical acceptance: frame gates,
presentation, observer/noise calibration, plateau, retired-owner/resource growth,
and independent process/environment qualification remain outstanding. Full-mode
records are retained separately; this tool does not introduce an idle CPU gate.
Missing pairs, failures and unsupported evidence stay visible, without survivor
selection or replaying old v2 records under this amendment.

```sh
python3 -B docs/qa/20261124-control-app/performance/analyze_metric_eligibility.py \
  PATH_TO_NEW_CAMPAIGN_JSON --evidence-root PATH_TO_EVIDENCE_ROOT
```

JSON goes to stdout; exit 2 always means no whole-capture qualification. Save it
as a new report. The original analyzer's default strict behavior and all original
failed reports are unchanged. Synthetic unit fixtures exercise parsing/arithmetic
only and are never measurement evidence.

## Callback correlation: next independent diagnostic

SDK slot mapping was checked: public `DEADLINE=13`,
`FRAME_TIMELINE_VSYNC_ID=14`. AOSP's Window observer requests
`waitForPresentTime=false`; its reporter separates that path from present-time
observers, and JankTracker can adjust deadlines for triple buffering. The public
ID is a timeline correlation identifier, not a documented unique callback counter.
These facts do **not** establish the OEM cause of the observed paired callbacks.
See [FrameMetrics](https://android.googlesource.com/platform/frameworks/base/+/refs/heads/android16-release/core/java/android/view/FrameMetrics.java),
[Window observer](https://android.googlesource.com/platform/frameworks/base/+/refs/heads/android16-release/core/java/android/view/FrameMetricsObserver.java),
[reporter](https://android.googlesource.com/platform/frameworks/base/+/refs/heads/android16-release/libs/hwui/FrameMetricsReporter.cpp)
and [JankTracker](https://android.googlesource.com/platform/frameworks/base/+/refs/heads/android16-release/libs/hwui/JankTracker.cpp).

Root's next short, independently declared app-scoped diagnostic should preserve:

1. Exact APK/process birth/owned Window, trace configuration, raw trace and clock
   mappings; capture callback records concurrently with SurfaceFlinger FrameTimeline.
   Query the actual trace processor schema before selecting version-specific fields.
2. Read-only `dumpsys gfxinfo EXACT_QA_PACKAGE framestats` before/after with complete
   original headers, collection times and bounded-ring limitations. Do not interpret
   aggregate rendered counts as independent frames or zero DisplayPresentTime as
   presentation. Old52's ring/aggregate mismatch is diagnostic, not B264 evidence.
3. Correlation rows keyed by process birth, owned surface/window mapping, public
   vsync ID and intended-vsync timestamp. Independently retain trace surface frame
   token/buffer identity and expected/actual timing where actually available. Keep
   one-to-many, unknown, missing and conflicting matches explicitly unresolved;
   clock-domain mapping and surface ownership must precede a join.

Do not choose the later/looser deadline, deduplicate by vsync ID, or promote a
conservative min-deadline/max-cost envelope into original frame acceptance.
Keep this trace out of paired CPU observations because tracing changes overhead.
If exact presentation correlation remains unavailable, report that limitation and
continue complete functional/CPU/PSS capture with the declared metric scope.

The candidate's original 300 cycles completed but recorder close failed; its
orientation changed near navigation start, so it is not a stable matched cost
sample. Raw high unknown-delay tails do not locate an app bottleneck: per-action
accessibility traversals and process PSS sampling are inside the observer. Root's
separate Settings-readiness production work and a low-overhead input/frame trace
can test that hypothesis; this amendment makes no production-source change.

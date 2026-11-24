# `control-performance-v1` sample contract

This is a proposed future capture interchange format, **not a collector**, and
does not make the current private-display runner capable of these measurements.
All fields below are required unless marked optional. `capture-template.json`
is an intentionally incomplete envelope with **no measurements**. Its null
hashes/receipts must fail validation. `test_analyze.py` contains generated
**synthetic unit-test cases**, never Android evidence.

The standard-library validator is `validate_run` plus `analyze` in `analyze.py`.
JSON must have unique object keys, finite numbers and correctly typed integer,
boolean and array fields (booleans are not integers). No credential text, URLs,
editor/page contents or unrelated-process information belongs in any field or
referenced artifact. Event IDs are contract step labels, not displayed content.

## Envelope

| Field | Type / semantics |
| --- | --- |
| `schema` | Literal `control-performance-v1`. |
| `data_kind` | `android_capture` or `synthetic_test`; no automatic promotion. |
| `builds` | Objects `baseline`, `candidate`, described below. |
| `protocol` | Preregistered contract fields below. |
| `artifacts` | Map of operator-chosen ID → `{ "path": "relative/public/file", "sha256": "64 lower hex" }`. Paths must stay beneath explicit `--evidence-root`; no absolute paths, `..`, symlink components or nonregular files. Files are streamed for SHA-256, never executed or decoded as secrets. APKs, DER signer certificate, source/adaptation/collector manifests, functional/capture/calibration receipts and raw observations belong here. |
| `runs` | Array of all attempted run blocks; never delete failures. Empty scope or absent declared workload samples cannot pass. |

Each build contains:

* `control_commit`, `library_commit`: full 40-hex revisions, bound by root's build
  receipt, **not discovered/proven from the installed APK**.
* `app_sha256`, `test_apk_sha256`, `signer_sha256`, `source_manifest_sha256`,
  `adaptation_sha256`: 64-hex. Corresponding `app_artifact`, `test_apk_artifact`,
  `signer_artifact`, `source_manifest_artifact`, `adaptation_artifact` reference
  `artifacts` entries whose hashes must exactly agree. Use the empty-file hash
  for a genuinely empty adaptation diff, with that empty artifact present.
* `package`, `variant`: nonempty identifiers. The two roles can have distinct
  reviewed QA packages. `debuggable`, `profileable`, `minified`: booleans; only
  false/true/true qualifies. `build_receipt`: artifact ID binding source and
  toolchain, resolved dependencies, native payloads, APK/test APK, mapping,
  signer and adaptations. The analyzer validates file identities and label
  consistency, **not APK signatures or the semantics of that build receipt**.
  Root's independent audit is mandatory. Both arms require the same signer.

`protocol` contains:

* `collector_sha256`, `collector_artifact`: exact source/packaging of the common
  future collector. `workload_contract_sha256`, `workload_contract_artifact`:
  pre-capture contract covering workload IDs, populations, seeds, environment,
  observer cadence, state endpoints and declared adaptations. Do not hash a
  self-referencing capture document; these are separate immutable artifacts.
* `normal_flow`: `baseline` and `candidate`, each `{ "status": "pass",
  "receipt": "artifact-id" }` after the **exact** build's actual flow succeeds.
  `not_run`, missing receipt or failed normal flow prevents qualification.
* `workloads`: map of chosen semantic IDs to kind. Kinds are `cold_start`,
  `warm_start`, `interaction`, `steady`, `lifecycle`, `idle_connected`,
  `idle_disconnected`. Do not mix different actions in one ID. Changing scope
  after seeing results requires a new contract retaining the failed attempt.
* `plateau_noise_kib`: optional nonnegative integer, or null. Baseline-calibrated
  tolerance for the late-window PSS median difference. If provided,
  `plateau_calibration_receipt` must name an artifact proving the allowance was
  selected before candidate analysis for this exact process/workload/cadence.
  Null yields an insufficient plateau gate; there is no automatic default.

## Run block

`id` is a unique nonempty string. `workload` references the declared map. `role`
is `baseline` or `candidate`; `sequence` is a globally unique nonnegative integer
in actual chronological order. `pair_index` is zero-based within each workload,
contiguous; `order` is `AB` or `BA`. A is baseline. Pair arms are adjacent global
sequences, nonoverlapping, one of each role, with alternating order across pairs.
At least two pairs are required even for descriptive order balance. Five pairs
are necessary for the CPU bound; cold/warm require 20 launches per arm.

`start_ns`, `end_ns` are monotonic nanoseconds with end > start. All sample clocks
are converted to this domain in the archived proof. `observed_build` is an exact
copy of the declared arm's full build object, backed by installed public APK
hashes and root's source receipt. Mismatch invalidates that run. It is not a
replacement for independently checking those hashes on the device.

`process`: `{ "name": "exact.main.package", "pid": integer, "uid": integer,
"start_uptime_ms": integer }`. Values are positive; birth precedes run end.
Cold runs contain one launch with birth inside its event interval, and a fresh
PID/birth tuple for every run. Warm runs contain one launch, preexisting birth
and the same main-process tuple throughout the workload. UID is stable per arm.
Lifecycle cycles also retain one tuple through all 100 cycles. Do not use PID
alone, activity relaunch, or test-runner restart as process provenance.

`config` must be identical across **all pairs of one workload**, including extra
fields. Required fields:

| Fields | Units / meaning |
| --- | --- |
| `device_id_sha256`, `os_fingerprint`, `api`, `abi` | Stable pseudonymous device identity; OS build, integer API and ABI. |
| `display_kind` | `physical` or `private_virtual`. All virtual runs remain diagnostic, even when metrics meet budgets. |
| `display_px`, `floating_bounds_px`, `insets_px` | `[width,height]`; `[x,y,width,height]` inside display; `[left,top,right,bottom]`; nonnegative integers. Actual dimensions, never a 320×720 fixture substituted for the production window. |
| `window_mode`, `orientation`, `density_dpi`, `font_scale` | `floating`; actual orientation; positive density and scale. |
| `refresh_hz`, `refresh_mode_id` | Actual observed positive Hz and integer mode, not a guessed 60/120 Hz target. |
| `locale`, `animator_scale`, `webview_version`, `power_mode` | Actual locale, nonnegative scale, exact provider/version (`not_used` only if not instantiated), charging/power policy. |
| `network_mode`, `fixture_sha256`, `seed` | Preregistered connectivity, exact public fixture hash and integer seed. |
| `memory_interval_ms`, `environment_interval_ms` | Positive observer cadences. Gaps over twice the configured cadence are insufficient. CPU block durations must match within one T so padding a candidate with idle time cannot lower its apparent CPU rate. |
| `thermal_band_c` | `[low,high]` measured preregistered battery-temperature band. No hardcoded universal temperature limit. |
| `input_mode`, `process_scope` | Exact input route (physical touch / real IME / accessibility etc.); v1 scope literal `main_process_only`. Even real-IME-labeled records do not automatically establish IME acceptance. |

`environment` is a time-ordered array `{ "at_ns": integer, "refresh_hz": number,
"mode_id": integer, "thermal_status": 0..6, "battery_c": number }`. Include run
start/end exactly, periodic metadata and every observed display/thermal change.
Refresh/mode must match config throughout; all thermal statuses must be NONE (0),
with temperatures within the declared band. Mode/status observer coverage is
required in addition to endpoint polling.

`capture` contains:

* `raw_artifact`, `proof_artifact`: raw sample and independent capture/state/
  inventory/clock/isolation proof artifact IDs. A local hash proves preservation,
  not the truth or completeness of the record. Root reviews contents separately.
* `collector_sha256`, `workload_contract_sha256`: match protocol exactly.
* `frame_source`: `android.view.FrameMetrics`; `memory_source`:
  `android.os.Debug.MemoryInfo`; `clock`: `monotonic_ns`.
* `complete`, `workload_verified`, `all_owned_windows`, `environment_continuous`, `independent_pair`,
  `cold_process_proven`, `warm_process_proven`, `presentation_correlated`,
  `retirement_observed`: explicit booleans backed by proof, false when unobserved
  or inapplicable. `workload_verified` requires all declared state, content and
  completed-work checks. Only relevant gates use the last five; startup also
  requires `presentation_correlated` for its presented ready-state endpoint.
  `independent_pair` is
  a claim requiring a repeatable reset/cooldown protocol, not something the
  analyzer infers from timing ticks.
* `dropped_records`: nonnegative integer covering collector serialization/queue
  loss beyond the FrameMetrics callback drop counts. Any positive loss is
  insufficient; never insert zero for unknown loss.

## Samples

`frames` is an array (possibly empty when that kind does not require frames):

```text
window_id: opaque owned-window ID, stable only for its lifetime
intended_vsync_ns, vsync_ns: FrameMetrics timestamps in mapped monotonic ns
vsync_id: API 36+ FRAME_TIMELINE_VSYNC_ID (nonnegative integer)
total_duration_ns: TOTAL_DURATION; deadline_ns: positive DEADLINE (API 31+)
first_draw: FIRST_DRAW_FRAME converted to boolean
dropped_since_last_callback: nonnegative listener drop count
```

Unique `(window_id,vsync_id)` per run. Timestamps lie within the captured interval.
Unsupported metrics (`-1`) are not zero-duration frames; preserve the raw failure
and report unsupported capture. Record other FrameMetrics stage/GPU durations
as optional extra fields for diagnosis, without summing overlapping timings.

`events`: array of `{ "id": "contract-step-id", "ok": boolean, "start_ns":
integer, "complete_ns": integer, "feedback": object-or-null }`. Event IDs and
counts must match in order across pair arms. Complete ≥ start, both within the
run. A failed event still has a terminal observation/timeout timestamp and an
associated failure; it is never converted to a fast success. Successful events
alone enter latency quantiles, but **any failed event fails the run/report**.
Startup kinds contain exactly one launch per run.

An interaction `feedback` object contains `source: surfaceflinger_frame_timeline`,
`window_id`, `vsync_id`, `presented_ns`, and `opportunities_ns`: all actual
presentation-opportunity timestamps after the input through the first presented
correct-state frame, including the final timestamp. The sequence must be strictly
increasing, end at presented time no later than event completion, and correlate
to the owned FrameMetrics frame. Completion is the declared observable ready
state, not an earlier logical callback that precedes all visible feedback.
The analyzer also rejects an opportunity count that cannot cover the elapsed
refresh periods. **It does not parse a compositor trace to independently prove
that no opportunity was omitted or that pixels showed the intended feedback.**
The referenced trace/state proof and clock conversion are required for root's
review. Missing correlation yields insufficient; an OnDraw timestamp is not an
alternative value for this field.

`cpu`: optional object `{ "source": "android.os.Process.getElapsedCpuTime",
"start_ms": integer, "end_ms": integer }`. Snapshots at the exact run boundaries
in the same identified process; no counter reset, subtraction across different
PIDs, wall milliseconds passed as CPU, or CPU-percent normalization by core count.
Steady/idle gates require it in every matched pair. Output preserves all paired
ratios and the exact order-statistic bound and confidence coverage.

`memory`: ordered samples containing `at_ns`, `pss_kib`, `java_used_bytes`,
`native_heap_bytes`, `threads`, `fds`, `windows`, `retired_owners`,
`retired_callbacks`, all nonnegative integers. Sources/cadence for resource counts
and owner observers belong in capture proof. For lifecycle, include `cycle`
1..100 **only on one settled post-retirement sample per cycle**, consecutively
across retained-process blocks. Extra periodic samples omit cycle. Each block
needs enough cadence coverage; `retained_pss` uses up to its final 20 samples.
Sampled peaks are not continuously observed allocation peaks. Zero owner counts
without a retirement witness do not qualify. Preserve raw heap/resource values
even though the 110% gate currently applies to total PSS only.

`failures`: array retaining every error/timeout/failed correctness/cleanup check,
recommended `{ "code": "stable-label", "detail": "scrubbed diagnostic" }`.
Do not include secrets or raw UI text. The analyzer copies this array and failed
event records to its output, including from invalid/unmatched runs. The original
input remains the authority for all samples; output includes its raw-byte hash.

## Output and limitations

Per-workload gates carry `pass`, `fail` or `insufficient`, numerical inputs and
limits or missing-evidence reasons. Input-schema/identity errors have top-level
`status: invalid`; observed failures remain visible separately. Otherwise failure
takes precedence over missing evidence, then insufficient, then
`synthetic_test_only` or `recorded_scope_gates_met`. `budget_status` is separate
from provenance/display/normal-flow prerequisites. Missing declared workloads
are insufficient. Outside-contract workloads receive no verdict.

Do not claim a failure ratio/quantile from incomparable arms: malformed pairs
are retained with pairing issues rather than averaged together. Even valid
numeric gates cannot prove externally attested capture facts. The analyzer does
not inspect the running phone, source repository, APK signature structure,
minifier output or actual rendered content. All broad acceptance flags remain
false, including for a physical-labeled, hash-consistent input with met gates.
Actual app correctness, real IME/TalkBack, subprocess coverage, observer overhead,
physical presentation and whole-council readiness remain independent obligations.

# Offline frame-correlation reader

Prepared for a future retained diagnostic capture. No actual trace has been
analyzed and no new device action is part of this directory. `analyze.py` uses
only Python's standard library and an **existing, hash-bound v49.0 ELF Trace
Processor**. The known local `control-perfetto-tools/trace_processor` file is a
v59.1 download wrapper, not that binary; it is deliberately not executed. A
processor and actual capture inputs are still required. No install/download
occurs in the reader. The fixture tests exercise SQLite queries and reader
logic; they do not establish compatibility with a live Trace Processor build.

The latest root-reported prospective app freeze is
`e4c20fbc9f47c9e24ac130fb42bb85cf97798ed9`, library
`e17bec64e38a2d4f1758f993dc1199a57b321a1a`; its actual APK bytes are pending.
This reader is candidate-neutral. The capture plan read for this work still
names `107/090`; it is retained unchanged. A future trace's actual identity
must come from its own capture/qualification receipts, never this document.

## Retained findings and scope

Read `../control-frame-correlation-minimal/PLAN.txt`, its config and capture
receipt writer, and the existing first-failure/diagnostic-continuation findings.
The prior baseline contains 593 repeated positive timeline-ID groups: 31
identical metric pairs and 562 differing only in deadline; two platform drop
reports remain a strict failure. The later diagnostic continuation has 7,496
callbacks and five platform drop reports, with its recorder close failure
preserved. Its earlier trace preflight failed before trace/instrumentation.
These findings do not identify an OEM HWUI cause or provide a compositor trace.
Hashes of these local inputs are recorded in `validation.json`.

Public timeline ID is a correlation key, not a unique callback counter.
All callbacks, conflicting deadlines, duplicate argument values, one-to-many
joins and incomplete slices remain visible. No deduplication, deadline choice,
nearest-time matching, replacement metric, gate relaxation or performance
acceptance is implemented.

## Inputs and invocation

Fill a **new** input document using `inputs.pending.json`. Supply absolute paths
and SHA-256 for the trace, untouched callback JSONL, its summary, capture receipt,
ownership evidence adapter and existing v49.0 processor. Keep raw capture names
and receipts. The capture receipt's `files[trace-basename]` must match the actual
trace's bytes/hash. Files are hashed again after analysis. The recorder header
and summary must agree on PID, UID and both process-start clocks.

`selection` identifies the exact recorder window, observed trace UPID/PID/start
time and owned layer. `ownership.pending.json` describes a separate prospective
adapter. Root can set its status to `root_reviewed` only after reviewing actual
same-attempt evidence; bind the trace/records hashes and exact selection, retain
the evidence references and review rationale. A matching layer name alone is
insufficient. The reader checks that external assertion's bindings, not its
semantic truth. Missing process birth or an unreviewed mapping prevents owned
matches; all extracted rows remain available for manual review.

```sh
python3 -B .tmp/control-frame-correlation-analysis/analyze.py \
  --inputs /absolute/path/to/new-actual-inputs.json \
  --output /workspace/control/.tmp/control-frame-correlation-analysis/new-attempt
```

Output must be a new directory beneath this one; it is private (0700/0600).
Queries, CSV, stderr, schema, extracted rows, pins and report are retained.
Exit **2** is deliberate even when diagnostic extraction succeeds: the result
is always inconclusive, `performance_pass=false`, `campaign_acceptance=false`.
Pending inputs fail before any executable is invoked. No original is modified.
This is an offline reader, not a capture driver or acceptance validator.

## Coverage before interpretation

1. Discover table columns via `pragma_table_info`. Missing columns are reported;
   there is no guessed fallback schema. Query caps (20,000 rows per result) fail
   visibly with raw output retained. No Trace Processor invocation (including
   version discovery) has an elapsed-compute timeout or watchdog. Record each
   query attempt as unknown before invocation; retain its terminal status when
   observed and any read/parse error. Unknown or failed attempts are not retried.
2. Retain every stats row, metadata row, clock snapshot and trace bound. Report
   nonzero loss/error/overrun/discard/parse counters, including configuration
   risks separately from a claim of actual loss. Preserve recorder drops/errors
   and `local_recorder_complete=false`. Check capture errors/start acknowledgement,
   closure state, 16-MiB cap, and `traced_final_flush_succeeded`. An expired detached
   session is not proof of final flush. Even zero counters and observed rows do
   not establish complete producer startup or continuity: this remains a manual
   review item in every report. Review raw metadata/receipt, producer first/last
   rows and actual startup/stop/flush evidence before drawing a causal conclusion.
3. Report per-family observed row counts and first/last timestamps, not a coverage
   percentage. Require at least two MONOTONIC (clock ID 3) snapshots with a common
   trace-time offset, a bracketed callback intended-vsync timestamp and trace
   bounds overlap. Changing/missing offsets are inconclusive; no interpolation
   across suspend or extrapolation. The 15-second capture starts before helper/
   instrumentation, so there may be no overlap with duplicated workload frames.
4. Enumerate exact-ID candidate joins below, retaining complete callback metrics
   and original JSONL line numbers. No candidate row is itself a classification.
   Global producer loss is reported even if candidate rows happen to join.

## Audited v49 query profile

The reader queries `slice` -> `__intrinsic_track` -> `thread`/`process`, and `args`
by `arg_set_id`. It recognizes these importer track types only:
`android_actual_frame_timeline`, `android_expected_frame_timeline`,
`graphics_frame_event`, plus HWUI `frameTimelineInfo(...)` slice names.

The joins enumerate:

* callback `metrics.vsync_id` -> HWUI `vsyncId`, constrained by selected UPID;
  the marker also supplies native `frameNumber` (not a callback ordinal).
* that timeline ID -> SF `Surface frame token`, selected UPID and exact `Layer name`;
  actual and expected surface rows remain separate arrays.
* native frame number + reviewed layer -> graphics `frame_number` + `layer_name`;
  preserve buffer/phase track IDs and names. Numbers/names are not globally unique;
  inspect lifecycle and timestamps, without choosing a nearest match.
* surface `Display frame token` -> actual display rows with that token and no
  surface token. One display can serve many surface frames. These are distinct
  identities, not a deduplication rule.

Producer stages, jank/present labels and incomplete durations are retained as
source evidence. They do not prove that two callbacks describe one queued buffer
or two presentations. Multiple native numbers/graphics tracks, missing IDs,
unobserved producer intervals and incomplete slices remain inconclusive.
Layer generation cannot be established from a name alone. OEM marker/schema
differences require review; the Android source is not proof of the device binary.
The v49 importer also suppresses repeated expected-surface tokens per process
(`frame_timeline_event_parser.cc`, retained source near line 349). Expected-row
counts therefore cannot establish callback or buffer multiplicity, even when
the extracted table and exact-token joins are complete.

`sources.json` binds retained small primary-source snapshots. Key sources:
[Android HWUI marker](https://github.com/aosp-mirror/platform_frameworks_base/blob/android16-release/libs/hwui/renderthread/CanvasContext.cpp),
[v49 importer and argument keys](https://github.com/google/perfetto/blob/v49.0/src/trace_processor/importers/proto/frame_timeline_event_parser.cc),
[v49 graphics importer](https://github.com/google/perfetto/blob/v49.0/src/trace_processor/importers/proto/graphics_frame_event_parser.cc),
[token relationships](https://github.com/google/perfetto/blob/v49.0/protos/perfetto/trace/android/frame_timeline_event.proto),
[track columns](https://github.com/google/perfetto/blob/v49.0/src/trace_processor/tables/track_tables.py),
[clock constants](https://github.com/google/perfetto/blob/v49.0/protos/perfetto/common/builtin_clock.proto).
The v49 shell CSV does not escape arbitrary embedded string quotes; the SQL
projects values as hexadecimal text while retaining NULL separately. Integers
never pass through floating point, including timeline IDs above 2^53.

Run the bounded synthetic tests with `python3 -B test_analyze.py` from this
directory. They exercise actual SQLite statements against a declared synthetic
schema, missing-schema handling, exact int64/CSV round trips, duplicate/conflict
preservation, one-to-many joins, identity/layer filtering, clock boundaries,
loss, expiry/flush and incomplete producers. They invent no trace result.

The no-watchdog correction is recorded separately in
`validation-no-watchdog.json`. Original `validation.json`, test logs and
`pending-check/report.json` remain immutable evidence for the initial reader
revision; their reader hash is superseded for use by the correction receipt.

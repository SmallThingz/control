# External normal-input FrameTimeline reader

Host-only implementation of Planck's `FINAL_METHOD.md` (commit
`130ac3a01356653e163b30ae40449452d076b7a3`, SHA256
`1e37a9a343c2fc8584e83b16d8879919594dfc5481a3969b394e63b90d47e7a8`).
The original method's file ceiling is superseded by the user's explicit
2026-11-25 no-file-cap amendment; commit094afc3 preserves the historical capped
reader. Current capture-v2 records positive buffer allocation separately, streams
without a file/duration limit, and stops/flushes on natural completion.
It is separate from the existing instrumentation/campaign analyzers. No metric
collector, app, observer, campaign order or acceptance gate is changed.

`extract.py` queries the already available v49 processor; `report.py` validates
one arm; `pair.py` describes one ordered baseline→candidate pair. All outputs
have `performance_acceptance:false`. Exit 0 means descriptive evidence is
structurally complete under this specification, **not** acceptable performance.
Exit 2 preserves an incomplete result. Outputs are exclusive new `.tmp` paths.
There is no retry, overwrite, duration timeout, row limit, nearest-time join,
favorable duplicate choice, dropped-row repair or automatic device operation.

## Fixed inputs and execution boundary

Baseline APK `eae025ec3b49f729c2c379504bb19eb20378b7980a0bb61c8dba72f796894c79`,
source `058abc651e8f94963518fcfb81737105f26b9cac`, library
`2ad480784da8e6a7724d1081d09b28a095fd9783`.
Candidate APK `903efdfcfa1a6ef4c01ab0a161da31dfe3c228f211e714021a72945a17bfe51f`,
source `bd555487b3c746c65006b606fe1dab2ac7197977`, library
`a0e6cc74e6a5b16e4a4717e614d08aadab02ba88`.
Both are the normally launched `app.smallthingz.control.uiqa.cloud` PhoneActivity.
These are prospective bindings, not claims of an external-input measurement.

Existing processor path:
`/mnt/downloads/dev/ai/control/.worktree/e4c20fb-final-rd/.tmp/perfetto-v49/trace_processor_shell`
(10,935,344 bytes), SHA256
`6af6f87e6521eec186e74c68c0c6eeeeb557556e368d0e4f563be5ce5d9d936b`.
No download, installation, processor execution or real trace analysis was
performed to develop this reader. Its recorded tests use SQLite and synthetic
rows, plus one already-generated producer ledger. USB capabilities and actual
v49 schema are still checked from the eventual trace, not asserted by host tests.

The operator supplies an exact trace file and new owned output directory. Example
invocations (preparation documentation only; no capture or input authorization):

```sh
python3 -B extract.py --processor "$PROCESSOR" --trace "$TRACE" \
  --trace-sha256 "$TRACE_SHA256" --output "$E/.tmp/extract-01"
python3 -B report.py --inputs "$E/arm-inputs.json" --output "$E/.tmp/report-01.json"
python3 -B pair.py --inputs "$E/pair-inputs.json" --output "$E/.tmp/pair-01.json"
```

The extractor probes table columns and retains **all** slices, their arguments,
processes, metadata, clock snapshots, bounds and stats. Each SQL query has its
original SQL, write-ahead dispatch, stdout CSV, stderr and terminal receipt.
NULL and UTF-8 strings are hex encoded; integers stay exact beyond 2^53, REAL
values use SQLite's 17-digit alternate-form representation. No SQL aggregation
or time/ownership filtering removes raw candidates. The report re-decodes those
saved CSVs and verifies exact query text, source hash and result equality; it does
not execute the processor again. The original trace remains the authority for
bytes preceding any importer transformation.

## Controller and receipt contract

The producer contract is `control-external-navigation-ledger-v1`; see
`CONTRACT.md` in Planck's `.tmp/control-external-navigation-v1` namespace.
The manifest/ledger/result field names are consumed unchanged. All 200 IDs must
be present in order (even Home→Settings, odd Settings→Home). One write-ahead
dispatch with `status:unknown` precedes each input. Its `boottime:null` and empty
evidence array are intentional; a journal entry is **not** a submission timestamp.
The before guard/visual follows that journal and precedes the drained exit-0 ack.
After guard and matching after visual confirm the destination; every odd ID has
one ≥250ms return settle. Multiple guard/visual rows remain separate. Host
monotonic timestamps are accounting only and never used to join trace frames.

Ack intervals can overlap earlier guard/visual intervals; only device interval
upper bounds must not regress. `block_end.boottime` is the existing final clock
sample, not a whole-block interval. A whole-block interval may additionally be
retained in `detail.whole_block_boottime`. Missing end, unknown clock, failed or
partial ledger, hash mismatch, missing physical evidence or incomplete count
makes the report incomplete. No missing event is synthesized. Relative evidence
paths must remain inside their attempt/receipt directory, including after symlink
resolution. Their exact hashes/sizes and before/after stability are checked.

`arm-inputs.json` schema is `control-external-frame-report-inputs-v1`, with six
descriptors `manifest`, `ledger`, `result`, `capture`, `ownership`, `extraction`.
Every descriptor has `{path,sha256,bytes}`. Paths are absolute or relative to this
envelope; these are actual paths, not guessed prefix substitutions. The result's
manifest/ledger digests must match the observed bytes. Duplicate JSON keys,
nonfinite numbers, malformed JSONL and an unterminated final line are rejected.

`capture` schema is `control-external-frame-capture-v2`:

- `manifest_sha256`, `trace:{path,sha256,bytes}`, `boot_id`, `machine_id`,
  `trace_clock_id:6`, `started_boottime:{lower_ns,upper_ns}`,
  `stopped_boottime:{lower_ns,upper_ns}`.
- `start_acknowledged`, `stop_acknowledged`, `flush_succeeded`,
  `producer_continuity_verified`, `natural_completion`: all true.
- `truncated:false`, `max_file_size_bytes:null`, positive integer `buffer_bytes`,
  `max_duration_ms:null`,
  `errors:[]`, nonempty `evidence:[{path,sha256,bytes}]`.

There is no trace-file byte ceiling or size comparison. Buffer bytes describe
allocation, not a file limit (16MiB is allowed); missing/non-null cap fields and
invalid buffer allocation are rejected. Truncation/loss remain incomplete. Start
acknowledgement's latest possible time must precede the block's earliest start;
stop's earliest time must follow the block's latest end. Trace bounds cover the
same entire uncertainty interval. No old 15s capture or new workload deadline
is admitted. All error/loss stats remain in the report. Nonzero error/data_loss
severity, parser errors (including v49's informational parser counter), lost,
dropped, discarded, overwritten, unpaired, failed, invalid, truncated or corrupt
stats are incomplete. Explicit successful final-flush stats and capture evidence
are both required; one does not substitute for the other.

`ownership` schema is `control-external-frame-ownership-v1`:

- `manifest_sha256`, `trace_sha256`, `boot_id`, explicit `machine_id`,
  `trace_clock_id:6`, `identity` exactly equal to manifest identity.
- `app_process` and `compositor_process` each have
  `{upid,pid,uid,start_ts,end_ts,machine_id}` matching exactly one trace process
  row. `start_ts` is required; `end_ts:null` is allowed for an unended process.
- `layer:{name,generation,valid_boottime:{lower_ns,upper_ns},evidence:[...]}`
  binds the actual task/window to one exact layer generation over the full block.
- `window_to_layer_verified`, `process_birth_verified`, `machine_verified`,
  `instrumentation_absent`: all true; `errors:[]`, nonempty `evidence:[...]`.

Explicit local `machine_id:null` differs from a missing field. Trace clock metadata
must contain exactly one `trace_time_clock_id=6`; both receipts bind the same boot
and machine. No clock3/host-time conversion or nearest anchor is invented. App
birth must lie inside the actual process-tick interval in the manifest. Missing
trace birth is incomplete; a matching PID/name is insufficient. Each process must
span the whole block. The layer generation must also span it.

These external receipt assertions are an explicit trust boundary. The reader
checks their hashes and consistency; it cannot establish that a screenshot is
truthful, an external window-layer observation is correct, a capture producer
stayed alive, or instrumentation was absent. Root must supply actual observations.
FrameTimeline lacks the Android window token/generation needed to infer this
binding internally. Do not construct it from a layer substring.

## Exact joins, denominators and preserved unknowns

App completion joins exactly one actual and one expected SurfaceFrame by
`(app_upid, exact_layer_name, surface_frame_token)`. Endpoint = actual slice end
minus expected slice end. Duplicate rows remain ambiguous even when equal.
Both actual and expected DisplayFrame tokens are retained independently.

Presentation follows the **actual** SurfaceFrame's DisplayFrame token and joins
exactly one actual and expected DisplayFrame by `(compositor_upid, display_token)`.
Endpoint = actual display end minus expected display end. Several SurfaceFrames
can legitimately reference one display: retain all relations, count that display
once in its own denominator. This is not choosing among duplicate display rows.
Missing or duplicated display rows remain incomplete. The expected SurfaceFrame's
possibly different display token is never used to pick a better presentation.

Only complete duration, valid prediction and known non-dropped presentation rows
produce endpoint samples. Dropped/unknown presentation, expired prediction,
duplicate arguments, wrong argument types, missing ownership and unmatched rows
remain visible. Every extracted frame row, its argument rows and raw indices stay
in the arm report, including unowned layers and unreferenced display rows. Other
explicit layers do not enter the selected-layer denominator. Unresolved owned
rows make the report incomplete; they are not exemptions.

Full-block membership is `definite`, `boundary_ambiguous`, `outside` or `unknown`.
For a join, use the whole span of both expected and actual slices: it is definite
only within latest possible block start and earliest possible block end. Possible
boundary overlaps are preserved and make the arm incomplete; they are never
silently cropped. Guard, screenshot, settle and other in-block work remains in
the distribution. There is **no causal transition→frame assignment**.

v49 importer limitation: expected SurfaceFrame starts are deduplicated internally
by `(upid,surface_token)` before layer insertion. This reader cannot reconstruct
suppressed source rows. If an owned layer's expected row is absent, report that
gap; never borrow another layer's expected deadline. All known importer limits
remain even when exported SQL rows are structurally complete.

Samples and omissions are separate. Distributions use every uniquely joined,
definitely in-block endpoint, exact integer nanoseconds, nearest-rank p50/p95/p99,
min/max and positive-overrun count. No outlier removal. An incomplete report may
contain a descriptive subset, explicitly labeled incomplete with its denominators;
that subset is not a successful arm. No refresh period or missed-fraction budget
is invented from a token, and app/compositor endpoints are never pooled.

## Pair and test limits

`pair-inputs.json` schema `control-external-frame-pair-inputs-v1` has exact
`baseline` and `candidate` report descriptors. The pair requires the fixed arm
identities, same pair/controller/reader/boot/transport/caller/geometry/workload/
policy, and nonoverlapping A-before-B block intervals. It preserves both endpoint
denominators and reports candidate-minus-baseline percentiles only. Incomplete
arms propagate. A single ordered pair cannot establish paired CPU confidence,
observer cost subtraction, an app-only causal effect or campaign acceptance.
Old p95/p99/missed-fraction/CPU gates and failed recordings are untouched.

Run focused host controls with no network:

```sh
EXTERNAL_TEST_OUTPUT="$OWNED_RAM/.tmp/host-controls" python3 -B test_external.py
```

The suite uses synthetic 200-transition ledgers, SQLite query fixtures, mocked
query failures and small hash-bound files. It never invokes the real processor,
opens a device connection or reads an actual recording. Test outputs remain in
owned RAM with no cleanup. The producer interoperability receipt separately
records 200 ack/completions from Planck's existing example02; FakeBackend's empty
evidence arrays and impossible synthetic birth/block chronology are explicitly
not physical evidence. No extra example or device run is required by these tests.

Current source checks are in `validation-no-file-cap.json` and package bindings in
`manifest-no-file-cap.json`. The original `validation.json` / `manifest.json`
bind the immutable historical capped source at commit094afc3; their 32-test run
is not relabeled as a fresh full-suite run of this amendment. Four focused delta
controls pass; loss, truncation, ownership, joins and acceptance behavior remain.
See `CAPABILITY.md` for the immediate read-only producer query and exact field checks.

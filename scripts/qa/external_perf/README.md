# External normal-input FrameTimeline reader

Reusable host analysis in dependency-free Node.js 24 or later. The source modules
are `extract.mjs`, `report.mjs`, `pair.mjs` and `test_external.mjs`.
`extract.mjs` queries an explicitly supplied, hash-pinned v49 processor against
an existing trace; `report.mjs` validates one arm from saved evidence without
executing that processor; `pair.mjs` describes one ordered baseline→candidate
pair. Capture/control runners and historical evidence archives are not part of
this reusable analysis surface.

All outputs have `performance_acceptance:false`. Exit 0 means descriptive
evidence is structurally complete under this specification, **not** acceptable
performance. Exit 2 preserves an incomplete result when the output destination
is valid. Argument/output errors also exit 2 without overwriting existing files.
Every output must be a new owned `.tmp` path outside the checkout, including
after symlink resolution. Runtime JSON/JSONL receipts remain the interchange
format. All JSON/JSONL records are external inputs/outputs or historical
artifacts; no records, generated receipts or fixtures are shipped in this
checkout. Example filenames below refer to operator-supplied external files.
There is no retry, overwrite, duration timeout, row limit, nearest-time join,
favorable duplicate choice, dropped-row repair or automatic device operation.
The capture-v2 contract requires positive buffer allocation, no file or duration
cap, and evidence of natural completion and flush. Existing campaign acceptance
thresholds are unchanged; this reader introduces no new performance threshold.

## Historical contract bindings and offline execution

The retained reader validates the following historical arm identities. These
constants are compatibility constraints of this analysis contract, not current
release selections, installed-device observations or deployment instructions.

Baseline APK `eae025ec3b49f729c2c379504bb19eb20378b7980a0bb61c8dba72f796894c79`,
source `058abc651e8f94963518fcfb81737105f26b9cac`, library
`2ad480784da8e6a7724d1081d09b28a095fd9783`.
Candidate APK `903efdfcfa1a6ef4c01ab0a161da31dfe3c228f211e714021a72945a17bfe51f`,
source `bd555487b3c746c65006b606fe1dab2ac7197977`, library
`a0e6cc74e6a5b16e4a4717e614d08aadab02ba88`.
The historical contract names `app.smallthingz.control.uiqa.cloud` PhoneActivity
for both arms. It does not establish which build is installed on any device,
that a new measurement exists, or that performance has been accepted.

The processor must have SHA256
`6af6f87e6521eec186e74c68c0c6eeeeb557556e368d0e4f563be5ce5d9d936b`.
Its path is supplied explicitly; this package does not install or locate a
processor. Host tests use in-memory SQLite and synthetic rows and never execute
a real processor, profiler or device command. Actual v49 schema is checked from
the eventual extraction, not asserted by these tests.

Run from the repository root. `E` must name an owned directory outside the
checkout. Extraction is an explicit offline operation on an existing trace;
these commands do not authorize or perform capture or input:

```sh
node scripts/qa/external_perf/extract.mjs \
  --processor "$PROCESSOR" --trace "$TRACE" --trace-sha256 "$TRACE_SHA256" \
  --output "$E/.tmp/extract-01"
node scripts/qa/external_perf/report.mjs \
  --inputs "$E/arm-inputs.json" --output "$E/.tmp/report-01.json"
node scripts/qa/external_perf/pair.mjs \
  --inputs "$E/pair-inputs.json" --output "$E/.tmp/pair-01.json"
```

The extractor probes table columns and retains **all** slices, their arguments,
processes, metadata, clock snapshots, bounds and stats. Each SQL query has its
original SQL, write-ahead dispatch, stdout CSV, stderr and terminal receipt.
NULL and UTF-8 strings are hex encoded; integers stay exact beyond 2^53, REAL
values use SQLite's 17-digit alternate-form representation. No SQL aggregation
or time/ownership filtering removes raw candidates. The encoded SQL specification
remains in `extract.mjs`; SQL and CSV evidence are preserved unchanged at the
external output destination. The report re-decodes those saved CSVs and verifies exact query text, source hash and result equality; it does
not execute the processor again. The original trace remains the authority for
bytes preceding any importer transformation.

## Controller and receipt contract

The consumed producer contract is `control-external-navigation-ledger-v1`.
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
JSON integer tokens and endpoint arithmetic retain exact int64 values using
BigInt when necessary and serialize them as JSON numbers, not strings. Decimal
and exponent tokens do not satisfy integer-only fields. File hashing streams
64KiB chunks and checks file identity, size and timestamps before/after each read;
all observed inputs and evidence are rehashed before the final report is written.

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
stayed alive, or instrumentation was absent. Supplied evidence must contain
actual observations; this package does not collect them.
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

Run bounded host controls with no network, device, profiler or JVM:

```sh
EXTERNAL_TEST_OUTPUT="$OWNED_RAM/.tmp/external-perf-hosttests" \
  node --max-old-space-size=128 --test --test-concurrency=1 \
  scripts/qa/external_perf/test_external.mjs
```

The default test output root is `/dev/shm/.tmp/external-perf-hosttests`;
each run creates a new retained synthetic directory. Node's built-in SQLite
module may print its experimental-feature notice. No dependency install is
needed. Synthetic 200-transition ledgers, SQL/CSV replay, exact int64 values,
clock snapshots, duplicate/unknown frames, loss and flush gates, workload and
settle boundaries, raw digests, input stability, symlink confinement and ordered
pair checks are exercised. Network and analysis process entry points are blocked
during tests; query failure tests use an injected runner and small synthetic files. Focused CLI
controls launch only Node with invalid arguments or import-only code, checking
script/checkout symlinks and import safety. Run only those controls with
`node --max-old-space-size=128 --test --test-concurrency=1 --test-name-pattern="^CLI (symlinks|imports)" scripts/qa/external_perf/test_external.mjs`.
The suite invokes no historical capture/control packets or producer examples.

These host controls establish reader behavior only. They cannot establish
physical evidence, device capability, capture continuity, real workload timing,
or a performance result. Historical receipts are not fresh validation of these
Node sources; extraction source pins must match the current query module.

## Offline reference and historical artifacts

[Schema and evidence requirements](CAPABILITY.md) describe the retained offline
checks. The unused frozen capture guide and its device-specific configuration
have been retired from the checkout. They are not current operating instructions.
Their exact historical versions remain at commit
`104ec7f8dc2fc20f29a07e51f58d18268c2f0b54`:

- [Historical capture guide](https://github.com/SmallThingz/control/blob/104ec7f8dc2fc20f29a07e51f58d18268c2f0b54/scripts/qa/external_perf/capture/README.md)
- [Historical diagnostic configuration](https://github.com/SmallThingz/control/blob/104ec7f8dc2fc20f29a07e51f58d18268c2f0b54/scripts/qa/external_perf/capture/usb903-navigation-diagnostic-01.pbtxt)
- [Historical device capability handoff](https://github.com/SmallThingz/control/blob/104ec7f8dc2fc20f29a07e51f58d18268c2f0b54/scripts/qa/external_perf/CAPABILITY.md)
- [Historical source manifest](https://github.com/SmallThingz/control/blob/104ec7f8dc2fc20f29a07e51f58d18268c2f0b54/scripts/qa/external_perf/manifest-no-file-cap.json)
- [Historical validation record](https://github.com/SmallThingz/control/blob/104ec7f8dc2fc20f29a07e51f58d18268c2f0b54/scripts/qa/external_perf/validation-no-file-cap.json)

These records bind their historical sources and observations, not the current
Node modules or a current device. Capture completion, schema availability and
passing host controls do not establish accepted performance. No accepted
performance result is supplied by this package.

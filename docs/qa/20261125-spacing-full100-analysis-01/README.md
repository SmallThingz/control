# Actual spacing3c16 / observer06 full100 result

**All three absolute p95 frame-overrun gates fail; navigation p99 also fails.**
Both JUnit tests passed in145.639 seconds. All100 navigation,100 edit/Undo and100
theme/Undo cycles completed, with301 snapshots and2,881 recorded frames. Strict
inspection has no structural issues or workload failures, and all recorder
loss/error counters are zero. Those successful checks do not override timing
failures or establish production acceptance.

| Workload | Frames | p95 overrun ms | p99 overrun ms | Result |
| --- | ---: | ---: | ---: | --- |
| Navigation100 | 479 | 31.414557 | 40.121941 | p95 and p99 fail |
| Edit/Undo100 | 1,182 | 7.537468 | 13.128620 | p95 fails |
| Theme/Undo100 | 1,209 | 4.715449 | 9.132144 | p95 fails |

Limits remain **p95<=0ms and p99<=1000/recordedHz ms**; the captured refresh rate
is60Hz, giving16.666666666666668ms. No metric functions, budgets or workload
counts changed. All4,610 records, eight complete blocks,1,409 events and2,881
frames were retained. Duplicate IDs, unknown IDs, unattributed callbacks and
platform-reported drops are zero. No callback was deduplicated or reassigned.

The compact [actual result](analysis/result.json) is19,992 bytes, SHA256
`75cee88cb28cc3750730184383b32757a1098bc60880ae4e13c3a9ec6d37cde6`.
The full strict result remains RD,292,863 bytes, SHA256
`c52f73523949b65a1efff697529797995d51d28b652ca0a28b0d72e175630064`.
Its qualification remains `insufficient`; physical/paired/production acceptance
remain false. This single unpaired diagnostic is not a campaign slot.

## Actual artifact and runtime binding

QA SHA256 `3c16ae6ce82fdf32f9edabd7109ec595a19b82168e43e563530c1dae3ca2baaa`,
source `01be3f8e1f87b9a7668b64a2ab84df34ff406583`, library
`d3aced695a49d193f32edfb9abb21236c5147bfc`.
Observer SHA256 `06fcdc3421bffbac24b8e434a33c5d3f2c23f0bec83feb21c8e4d9c8d869c03c`
retains separate source3d8c/librarye17 and original build-target e4/f233 provenance.
The later b4 hidden-controller candidate is not part of this capture.

The [actual invocation](receipts/invocation.json) selects the entire two-test
`ControlPhysicalPerfTest`, mode `perf-active`, under
external-floating-fresh-v4,1000x1600/421dpi/rotation0/display0,
bounds[40,300,1040,1900]. Full100 driver20ee/profile9a20 and the spacing
compatibility receiptbaee are bound in ROOT's [admission](receipts/admission.json).
The fresh [fit](receipts/fit.json), SHA9825af, records ROOT's individually viewed
Home, Settings, lower empty fields and returned Home, then closure of task37347.
These are ROOT's observations; this host lane did not view those screenshots.
The fit's actual schema/keys are preserved verbatim, not rewritten into an old
example shape.

ROOT retained an earlier manual-helper hold caused by stale b13 APP/DRIVER pins
before the first Settings input, then corrected those constants (reported helper
prefix5354). That failed preparation and its source correction belong to ROOT's
separate update/fit evidence and are not relabeled as a successful input here.
The full100 invocation uses its unchanged20ee driver and8ad launch helper.

ROOT reported known terminal, closed/drained output and phone yield before this
analysis was authorized. The [terminal](receipts/terminal.json) has shell exit0,
errors[], launch_consumed=true, no retry. Raw stdout is4,253,945 bytes,
SHA256 `4b076172c80ab4b6d3d41fd2fe4bfe36cc4cdfcf2c071e58e2e22b31dadafe49`;
stderr is empty. Actual stdout contains `OK (2 tests)` and Time145.639.
Original pre-dispatch unknown receipts remain alongside their known terminals.

## Endpoint count correction and limits

The original [root-postchecks.json](receipts/root-postchecks.json) has **seven
aggregate true checks**, not fourteen independent checks. ROOT corrected its
premature fourteen-count statement before issuing the separate
[expanded receipt](receipts/root-postchecks-expanded.json), SHA256
`97b027b52a1592f7f9191c3af3347539f46e7eabbcd8875d25abead20972aa11`.
That later receipt has **fourteen explicit true checks**, derived only from
retained before/after data, with no additional device call: device1; production
package/UID/APK/processes/services5; semantic QA registry/installed/retained
inventories3; target/observer/focus/IME/external-activity5. Both original receipts
and the correction remain preserved.

The raw global registry stdout hash **changed**. Semantic inventory equality is
not whole-dump preservation. Neither receipt proves every private byte or
continuous isolation/foreign load. ROOT reports original Reverb task37175,
window94c2496/activity49513882 restored, inactive QA guards passed, and phone
yielded. This host lane binds ROOT's endpoint receipts, not an independent device
observation or a new cleanup operation.

## Execution, comparison and custody

Exactly one existing decoderaf2 invocation exited0 and reconstructed all five
exports with matching transport/raw digests. Exactly one existing
`analyze_recordings.inspect_attempt` invocation exited0, using the hash-pinned
eight-file analyzer and observer profilea4fd. Profilea4fd's proof4972 remains
historical903 identity; spacing's static compatibility is separately boundbaee.
No proof replay, new analyzer, build or device command occurred here.

The stopped preparation template was preserved. The runnable wrapper has only
its declared target/path/hash/label changes and the three fresh closed-output
substitutions in [source-adaptation.json](analysis/source-adaptation.json).
Metric modules are byte-identical to the full903 method. Original capture,
decoded exports, code and prior comparison inputs matched before/after hashes.
ROOT's terminal, both postcheck receipts, fit/admission and invocation also
remained identical during execution. Archival validation did not rerun analysis.

The old903 comparison is unpaired and descriptive, with the same observer06:

| Workload | Old903 p95 ms | New3c16 p95 ms | Old/new CPU ms per completed cycle |
| --- | ---: | ---: | ---: |
| Navigation100 | 34.114171 | 31.414557 | 236.98 / 238.16 |
| Edit/Undo100 | 7.280563 | 7.537468 | 296.02 / 289.67 |
| Theme/Undo100 | 5.238484 | 4.715449 | 302.73 / 294.92 |

These deltas do not isolate spacing, marker/status or scheduling effects, and
cannot establish the existing paired CPU/memory/campaign gates. All previous
full903/F1 failures remain unchanged. New navigation missed fraction is0.365344
versus old0.344609; even a descriptive p95 decrease is not blanket improvement.

Canonical RD attempt:

```text
/mnt/downloads/dev/ai/control/.worktree/e4c20fb-final-rd/.tmp/usb-qa-e4-20261124/active-spacing-full100-01
```

Decoded exports are under `export-inspection-01/control-perf-export-_4b64swr`;
retrieval SHA256 is `068f01627bf58442662eb16425cc144f365eaf66645bee1192581e74812ba4c5`.
Strict/full and compact analysis are under `strict-analysis-spacing-c790-01`.
Thirty small original text files (76,737 bytes) were copied and byte-verified.
The first local archive check caught one added trailing newline on each ROOT
postcheck JSON, whose originals have no final newline. Canonical RD files and
tar members were unchanged. Both failed import copies and the separate exact-byte
correction are retained in `import-failures/` and `import-reconciliation.json`;
the subsequent verification passes without rerunning metrics.
The18,425-byte RD public archive has SHA256
`aa6d1ee7553e62e556bfdcb3770f6e349d1be8586d4b6fa77dcdd1f26a8853a8`.
[transfer-manifest.json](transfer-manifest.json) binds original paths/hashes and
RD-only artifacts. Raw stdout, screenshots, records and full strict output stay
on RD. No credentials or raw private UI were copied to Git.

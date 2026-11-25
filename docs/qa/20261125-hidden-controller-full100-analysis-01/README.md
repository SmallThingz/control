# Actual hidden-controller b4 / observer06 full100 result

**All three absolute p95 frame-overrun gates fail; navigation p99 also fails.**
The unchanged decoder and strict inspection each ran once. All100 navigation,
100 edit/Undo and100 theme/Undo cycles completed. Both JUnit tests passed in
145.361 seconds. Strict issues and workload failures are empty, and all recorder
loss/error counters are zero. Qualification remains `insufficient`;
paired, physical and production performance acceptance remain false.

| Workload | Frames | p95 overrun ms | p99 overrun ms | Result |
| --- | ---: | ---: | ---: | --- |
| Navigation100 | 486 | 32.937940 | 40.278249 | p95 and p99 fail |
| Edit/Undo100 | 1,187 | 7.595913 | 11.268552 | p95 fails |
| Theme/Undo100 | 1,214 | 4.959149 | 9.710148 | p95 fails |

Limits remain **p95<=0ms and p99<=1000/recordedHz ms**. Recorded refresh is60Hz,
giving16.666666666666668ms. Existing metric functions, comparison eligibility,
workload and budgets were not changed. No cap or runtime watchdog was added.

All4,630 records remain retained: 2,901 frames, 1,409 events, 301 snapshots,
eight complete begin/end blocks, one header and one window attach/detach pair.
Unknown IDs, duplicate callbacks and platform-reported drops are zero.
**Three callbacks have no run attribution.** They remain in the raw records and
the result's `frame_identity.unattributed_callbacks`; none was deduplicated,
discarded or manually reassigned. The unchanged strict analyzer reports no
structural issue, which does not establish complete frame attribution.

The [compact result](analysis/result.json) is20,184 bytes, SHA256
`0c04bd5b5c462e6e706dc18c094bc2f1192be64890f38442fa25016c3a425b87`.
The full strict result remains RD,292,855 bytes, SHA256
`447ca1eea4841fee824a26ac59372e058e0d25e02b2577692978d69ab29e5d65`.
This is one unpaired diagnostic, not a qualified campaign slot or a causal test
of the four-line hidden-controller change.

## Exact capture binding

QA SHA256 `1037856f948024f5040f8ac4d6b29741d91a9a0f9b23a49bfbf747bd7a55d2c8`,
source `b4d1fae436b01b18ee74a29929b34837977dbbaa`, library
`d3aced695a49d193f32edfb9abb21236c5147bfc`.
Observer SHA256 `06fcdc3421bffbac24b8e434a33c5d3f2c23f0bec83feb21c8e4d9c8d869c03c`
retains source3d8c/librarye17 and its original e4/f233 build-target provenance.
The separate compatibility supplement2853567 binds this candidate's mapping
`9b78dfa61b927678bff8fc71c3814e6814960dd58f1faf2b6ab552c1ded1c45a`.

ROOT's [admission](receipts/admission.json) binds full100 driver8c0007,
profilee41f01 and compatibility2853567. The [actual invocation](receipts/invocation.json)
selects the whole two-test `ControlPhysicalPerfTest`, `perf-active`,
external-floating-fresh-v4,1000x1600/421dpi/rotation0/display0,
bounds[40,300,1040,1900], helper8ad and250ms settling. No shortened test was used.

The [fresh fit](receipts/fit.json), SHA
`f6ef4a1e1b1e7de30f46a8155c462a77a24d46c9c11aceb96d9a2a08428a1758`,
records ROOT's individually viewed Home, Settings, lower empty fields and
returned Home; owned task37353/windowd5c7645/activity54419813 was closed before
the run. This lane binds ROOT's observations and did not inspect the phone/UI.
Fit/admission schemas and bytes are preserved exactly.

The [terminal](receipts/terminal.json), SHA
`caa6fb8074c2eb531e8ff926188958e71965b2c2d638adf93ad6ce19ba6f193c`,
has known shell exit0, errors[], launch_consumed=true and no retry. Raw stdout is
4,255,169 bytes, SHA
`1cb02af98b2ccfca2855199cd2675bcb074d724f0ee781e9e40d6da253f79e18`;
stderr is empty. Original pre-dispatch unknown receipts remain alongside known
terminals. ROOT reported session281474976710657 closed/drained, exit0 at chunk7054,
before authorizing this host analysis. That ROOT-owned session was not polled.

## Scoped endpoint evidence and yield

[ROOT's expanded receipt](receipts/root-postchecks-expanded.json), SHA
`cc71df2595d0113edeafd3f79ccddaf9b7a8c85697661e8e7fd896f75a897a34`,
contains14 explicit true checks: device1; production package/UID/APK/processes/
services5; semantic QA registry/installed/including-retained inventories3;
target/observer/focus/IME/external-activity5. Before/after hashes and all input
receipts matched during decoding and inspection.

The raw global registry hash changed. Semantic inventory equality does not imply
raw whole-dump preservation, preservation of every private byte, or continuous
isolation. ROOT records completed before/after inactive QA guards and original
Reverb37175/activity49513882/window94c2496 restored, with no owned UI, job,
profiler or restoration debt. These are ROOT's endpoint evidence and reports,
not a new host-lane device observation.

ROOT reported lease080d4 release returned `INVALID_ARGUMENT` after expiry;
**this is not a successful lease release**. ROOT separately reported actual
phone-yield message25311. The earlier authorization receipt retains the then
unknown yield ID; the later [root binding](analysis/root-bindings.json) records
the exact reported25311 without rewriting it. Ordinary tracing remained under
ROOT's separate AllDoc peer handback coordination.

## Execution, original failure and comparison

The first host launch wrapper failed Python parsing because a receipt keyword
was named `yield`. No statement or decoder executed. The original
[failed command](dispatch/decode-dispatch-01.sh) and
[failure receipt](dispatch/decode-dispatch-01-outcome.json) are retained.
The successor changes only that receipt key to `yield_report`.

That successor invoked decoderaf2 once and exited0, reconstructing all five
exports with matching raw/transport hashes. Its actual decoded directory is
`export-inspection-01/control-perf-export-tqe6vsz8`; retrieval SHA is
`c7cddd3177d13941fd9a04814bf2ef0e74d12ed7044b4a178819660014e41560`.
The stopped template remains unchanged. Its runnable copy removes exactly the
leading stop and fills the three actual closed-output placeholders, as recorded
in [source adaptation](analysis/source-adaptation.json).

One existing `analyze_recordings.inspect_attempt` invocation exited0. All eight
analyzer/profile files match the retained manifest. Observer profilea4fd's
proof4972 remains historical; the candidate supplement is separately bound.
Inputs before/after are identical. There was no metric rerun, proof replay,
build, device call, frame reassignment or foreign-process inspection.

The closed3c16 comparison is unpaired and descriptive, with the same observer:

| Workload | 3c16 p95 ms | b4 p95 ms | 3c16 / b4 CPU ms per cycle |
| --- | ---: | ---: | ---: |
| Navigation100 | 31.414557 | 32.937940 | 238.16 / 235.86 |
| Edit/Undo100 | 7.537468 | 7.595913 | 289.67 / 286.29 |
| Theme/Undo100 | 4.715449 | 4.959149 | 294.92 / 295.85 |

All three observed p95 values are numerically higher; this comparison does not
establish a causal regression. The small mixed CPU changes do not establish the
existing paired CPU/memory/campaign gates. All previous903/F1/3c16 failures and
original artifacts remain preserved.

Canonical RD attempt:

```text
/mnt/downloads/dev/ai/control/.worktree/e4c20fb-final-rd/.tmp/usb-qa-e4-20261124/active-hidden-controller-full100-01
```

Full and compact analysis are in `strict-analysis-hidden-controller-c790-01`.
[Transfer manifest](transfer-manifest.json), SHA
`fc6ebfa68a4814a44e9622b4ebf70955d5c4b8d2244b81f48997fa3c0f466d3d`,
binds34 original text files totaling91,047 bytes and RD-only raw evidence.
Every copied artifact verified byte-for-byte. The20,113-byte RD compact archive
at `strict-analysis-hidden-controller-c790-01/public-archive/public-analysis.tar.gz`
has SHA `d39e86d43aec907c3a7373e07c0d0be1155afce1ba3605d70ffa91fc2897e0df`.
Raw captures, screenshots, records and full strict output remain on RD. Compact
archiving did not rerun metrics or make further device queries.

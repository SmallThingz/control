# Combined bd555487 / observer06 USB diagnostic — actual result

**All three absolute p95 frame-overrun gates fail.** The whole-class workload
reported two JUnit tests passing in 145.711 seconds; root's retained endpoint
receipt has fourteen true checks. Strict inspection found no structural issues
or workload failures and no recorder loss. This is one unpaired diagnostic,
not performance, campaign or production acceptance. Accepted campaign slots
remain unchanged.

| Workload (100 cycles each) | Frames | p95 overrun, ms | p99 overrun, ms | p95 ≤ 0 ms |
| --- | ---: | ---: | ---: | --- |
| Navigation | 473 | 34.114171 | 41.058761 | FAIL |
| Settings edit | 1207 | 7.280563 | 12.423308 | FAIL |
| Theme draft | 1211 | 5.238484 | 12.190758 | FAIL |

The unchanged p99 limit is 16.666666666666668 ms: editing and theme are within
it, navigation exceeds it. The [strict result](analysis/result.json) records
4,632 rows, 2,903 frames, 301 snapshots and 1,409 events across eight complete
blocks. All 100/100/100 cycles completed. Recorder loss/error counters,
duplicate IDs, unknown IDs and unattributed callbacks are zero. No callbacks
were deduplicated, removed or reassigned. Empty structural `issues`/`failures`
lists do not override the failed absolute timing gates.

The actual target was signed QA
`903efdfcfa1a6ef4c01ab0a161da31dfe3c228f211e714021a72945a17bfe51f`,
Control `bd555487b3c746c65006b606fe1dab2ac7197977`, library
`a0e6cc74e6a5b16e4a4717e614d08aadab02ba88`. Observer
`06fcdc3421bffbac24b8e434a33c5d3f2c23f0bec83feb21c8e4d9c8d869c03c`
retains separate source3d8c/e17 and producer build-target e4/f233 provenance.
Fresh canonical06 proof4972, binder38e and resulte251 were bound in the reviewed
preparation packet. No proof was replayed during this analysis.

Root reported actual normal Home/Settings fit and closure of task37219 before
the run. The [fit receipt](receipts/fit.json) binds that root attestation; this
archive does not repeat or independently establish the visual observation.
Driver86fb/profilef12 ran the whole two-test `ControlPhysicalPerfTest`, mode
`perf-active`, at external-floating-fresh-v4, 1000×1600/421dpi/rotation0/display0,
bounds [40,300,1040,1900]. Root's raw [invocation](receipts/invocation.json),
fresh admission and pre-dispatch sample are preserved.

Root authorized processing only after terminal0 and the native stream were
closed/drained at approximately 01:03 UTC on 2026-11-25. The retained
[terminal](receipts/terminal.json) has known shell exit0, launch consumed and
no driver errors. Raw stdout is 4,273,470 bytes, SHA256
`81ab83ab2da73c4b4981abc25e456df60c30ddf5c0ce796347c2c7ac7d9b1dfe`;
stderr is empty. Pre-dispatch unknown receipts remain alongside their terminal
results; no retries or new device operations were performed here.

The [root postchecks](receipts/root-postchecks-01.json), SHA256
`7825d3dbb82208360ddbc1fb43af0a2a5b11994e387f1e8a12d9a3e93914ee45`,
record unchanged device, production public samples, target, observer, external
Activity identity, focus and selected IME, plus the raw/terminal/JUnit checks.
They are root-generated endpoint evidence, not continuous observation. The
JUnit evidence retained here is the two-test summary and terminal code; no
additional named-method pairing claim is made. No new root-result validator
was executed during decoding or archival work.

Exactly one decoderaf2 invocation recovered all five exports. Exactly one
`analyze_recordings.inspect_attempt` used staged analyzerc790 with exact
observer profilea4fd and target903e/bd555487/a0. The metric/parser/order modules
are unchanged. [Source adaptation](analysis/source-adaptation.json) and
[diff](analysis/source.diff) retain the sixteen literal/path/label changes from
the prior report runner; no metric function was changed. All raw, decoded,
code and previous-comparison inputs were identical before and after analysis.

Relative to the earlier F1/9b single diagnostic, the descriptive p95 differences
are −1.070703/−2.626397/−5.863127 ms for navigation/edit/theme. Both the app and
observer changed, and the observations are unpaired. These differences cannot
isolate an app, F1 or observer effect, provide a causal performance conclusion,
or replace a baseline campaign. Earlier failures and the original F1 result
remain unchanged. A conditional external-input proposal is separate work and
has not been executed by this archive.

Canonical RD attempt:

```text
/mnt/downloads/dev/ai/control/.worktree/e4c20fb-final-rd/.tmp/usb-qa-e4-20261124/active-lifecycle-diagnostic-01
```

Decoded payloads remain under `export-inspection-01/control-perf-export-ew8sjtnh`;
retrieval SHA256 is
`fbf654a72864754db90b1330588e16ca209d13b21c9aca35d68d5a39b89eee95`.
The full strict file remains at
`strict-analysis-lifecycle-c790-01/strict-attempt.json`, 292,869 bytes, SHA256
`47cbd0ca545c4b730fd3b95b1ef202631564b555474316e45f1c30ea71e08251`.
The compact result is SHA256
`b77d82de04b19d6fd0eb55fea5cc95696b3d2b6fe58380a13e48bbf8d9eb2c4a`.

Only 32 small original files were transferred (103,200 bytes uncompressed).
The 19,817-byte compact transfer archive has SHA256
`563b0fdc458894eda703d1a04b1f54743dea9274d884ef38e67fb62d116630e7`.
Raw stdout, screenshots, records, workload and full strict output stay on RD.
[Transfer manifest](transfer-manifest.json) binds every original and large
RD-only artifact. Archive verification reads only these compact files; it
does not rerun the decoder, analyzer, root checks or instrumentation.

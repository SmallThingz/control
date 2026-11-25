# Actual b13 Java sampling capture02

Root completed a separate fresh fit/warmup and binding, then recorded two
ordinary Settings/Home cycles under the owned Java sampler. All four navigation
inputs, stop/export/validation, and owned-task closure completed successfully.
**No performance acceptance is claimed.** Planck owns actual analysis; this
archive only preserves receipts, source bindings and root's visual observations.

The earlier [diagnostic attempt01](../20261125-b13-java-sampling-attempt-01/README.md)
was already committed as `cd2a41b650b0cf78ea7abca4f8e1b1ed10062b31`, including its
failed binding and mode hold with no measured navigation. That archive and the
earlier normal-trace archive remain unchanged. Capture02 has a distinct process,
context, state directory and private remote namespace.

## Actual sequence

| Stage | Retained outcome and limits |
| --- | --- |
| Fresh fit02 | Task37342, activity68636709, window3997429, UID11519, display0, bounds[40,300,1040,1900], content1000x1600, density421/r0. Original machine visual/onboarding flags remain false. |
| Warmup/continuation02 | Separate Settings click and Back completed before capture. These are two warmup inputs, separate from the four sampled navigation inputs. Raw saved images remain RD. |
| Binding-prep03 | Fresh process PID16440 / UID11519 / birth93505460. Exact QA plus NUL padding retains raw SHA256 `c2d294664fd1cab4d05c8dace6e3bbf4744259e0b77c39293ea76834350337d4`. Actual/attempt binding bytes match, SHA256 `83f3922bd9f621258c95b7d029d1531585c83a12e77731a7fa4cb945554e993c`. Full bindings are not copied. |
| Start/status | V5 start command terminal0/drained; original start `runtime_acknowledged=false` stays unchanged. Later status records exact owned AMS app/PID/user/private output/settings, streaming header, and `runtime_acknowledged=true`, with `completion=false`. |
| Private file | Status saw `regular file:2000:770:1:203031:283`. The original parent and explicit status/export parent rechecks all report `directory:2000:700:204392`. No permission rewrite or path normalization was used. |
| Navigation02 | `1-settings`, `1-back`, `2-settings`, `2-back` input terminals all exit0/drained. Eight before/after owned snapshots match the fresh fit. Method retains two cycles, four actions and 500ms quiet before/after; full APK hashing is outside the input sequence. |
| Owned stop | Targeted stop terminal0/drained. Its original `completion=false` remains unchanged; later export and decoder evidence are separate. |
| Export | AMS is inactive on both export samples. Before/after file stat is `regular file:2000:770:1:203031:200005`; remote hashes and retained host file match. Original export `completion=false` remains unchanged. |
| Decoder | Root's retained decoder exit0, `complete_art_stream=true`, 3,305 slices, `errors=[]`. This establishes the recorded format-completion check, not lossless sampling, attribution, latency, or performance acceptance. |
| Visual review | Root individually viewed all four saved images after sampler stop and task closure. Expected Settings/Home cycles were confirmed; Home controls, Theme and Permissions were readable. **Known b13 adjacent Provider-label spacing remains, pending a new spacing APK.** No new Start/credential input was made. |
| Close02 | Exact owned task37342 removal terminal0/drained; `closed.json` reports scoped samples restored. Caller Reverb task37175/activity49513882/windowe1838b0 restored. Target, observer, focus, IME, external-activity hash, device identity and exact production samples compare equal. |
| Release/yield | Claim `ea825...` release was **`INVALID_ARGUMENT`**, described as expired by root and expired/absent in the retained review. It is not success or a boolean. Root reported no USB debt and yield message/topic25229; the original review preserves those observations. |

The machine navigation result still says `semantic_review_pending=true`.
The later, separately retained [root visual review](root-visual-review.json)
records `semantic_navigation_verified=true`. Neither is rewritten. All four
image byte counts/hashes in that review matched the retained private images;
the archiver did not view them.

## Actual source bindings

| Source | SHA256 |
| --- | --- |
| V5 sampler | `41cf6ca8f01f5b9cd773ebab445f226110cb0bc60dfd64718c15347eae523dd0` |
| Navigation02 | `5552d09d052fe99fd1f43ee9ef1355c20caee78393ca485919f850618f3f8edf` |
| Root fit02 | `7e6311e1b1c3419512a3b208934f2fa58991d8bdfe82e3570d2e709575777f6c` |
| Continue02 | `219fa6ff86f15cf92957c7b36a97eee9b3da00bf28b5748213b415b1b9c3d0e4` |
| Bind03 | `c31f2298029ebf1312d23f58d8270f2a544b6a331211637442c9e229347308b0` |

V5 changes the navigation source pin and makes mode770 acceptance explicit in
status/export calls. Each such file check rechecks the exact pinned private
parent. Regular-file/UID/single-link checks, stable inode/size/hash comparisons,
process birth and AMS ownership checks remain. [source-bindings.json](source-bindings.json)
preserves the exact V4-to-V5 delta and fresh helper/path deltas. This is an archive
of actual execution, not a retroactive pre-execution review clearance.

Candidate remains the whole combined b13/e990/a0 with observer06 retained;
there is no isolated marker-effect claim, new APK claim, or observer execution.
Source-contract/OEM assumptions and the non-atomic observation/dispatch gap are
not converted into continuous ownership guarantees. `clock_alignment_to_boottime=false`
and `performance_acceptance=false` remain unchanged throughout the retained results.

## Retention and verification

```text
B=/mnt/downloads/dev/ai/control/.worktree/e4c20fb-final-rd/.tmp/usb-qa-e4-20261124
P=/mnt/downloads/control-usb-b13-update-fit-prep-20261125-01
```

Raw trace stays at `B/b13-java-sampling-02/export-01/trace.stdout`: **200,005 bytes**,
SHA256 `abf6105757d2236f6411e49ff43e069200bb0fa5a79e0a193ad5c8ada40f2386`.
Private screenshots, full AMS/process dumps, bindings, runtime device/transport
objects, private remote path and full context/baseline files remain RD.
Copied original fit source retains its static serial pin. No originals were
overwritten; Planck's analysis files were not read or copied.

[evidence-index.json](evidence-index.json) records 415 original-file descriptors.
Five bundles preserve 225 original UTF-8 receipts as exact JSON strings; the
original root visual-review file adds one standalone receipt. All 226 receipts
and six copied source/preparation files were byte/hash verified. Decoder stderr
retains its original bytes, including carriage returns; no decoder replay occurred.

[binding-redacted.json](binding-redacted.json) preserves descriptors and safe
binding/status/intent summaries while omitting private values.
[runtime-reduced.json](runtime-reduced.json) records 28 retained-process checks,
four device-binding equalities, three context-hash equalities and export hashes.
[navigation-reduced.json](navigation-reduced.json) binds the method, eight
structural snapshots, four terminal inputs and all four reviewed image hashes.

[closure-reduced.json](closure-reduced.json) retains the transitional post-remove
`STOPPING` record: some visibility flags were still true, task references remained,
and QA input/windows were empty. Later after/closed receipts establish the scoped
endpoint checks. Collection size/time and whole QA-registry hash differ; whole-dump
equality, all-task/process absence and continuous isolation are not claimed.
Root's no-debt observation and failed release remain separate in
[root-observations.json](root-observations.json).

Checks were limited to host archive bytes and retained-record comparisons.
No device calls, target imports, new tests, decoder rerun, replay, trace analysis,
builds or performance acceptance were performed by the archiver.

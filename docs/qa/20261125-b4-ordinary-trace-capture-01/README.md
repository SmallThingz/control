# b4 ordinary four-input trace capture and owned cleanup

Host-only archive of actual capture, ordinary navigation, owned fit and cleanup.
Trace analysis belongs to Planck and is excluded. Preparation sources already
committed through `32f4fde` to `d0d830a` are referenced by hash, not duplicated
or changed. Nine selected current RD preparation files match `d0d830a`, including
all six bound programs, expected config, source bindings and the original
runtime-pending template. Earlier archives are unchanged.

Candidate is signed QA
`1037856f948024f5040f8ac4d6b29741d91a9a0f9b23a49bfbf747bd7a55d2c8`,
source `b4d1fae436b01b18ee74a29929b34837977dbbaa`, library
`d3aced695a49d193f32edfb9abb21236c5147bfc`. This lane did not install or build it.

| Actual stage | Saved outcome |
| --- | --- |
| Fresh owned fit | task 37356, activity 109995618, window c31744e; 1000x1600 / 421 dpi / rotation 0 / display 0 |
| Warmup | separate Settings and Back terminals 0, drained |
| Ordinary navigation | Settings, Back, Settings, Back: four input terminals 0, drained |
| Capture owner | PID 31008, UID 2000, birth ticks 93754571 |
| Stop | exact owned capture absent; zero sessions |
| Restoration | original property string `false`; traced, traced_probes and traced_relay all `stopped`; confirmation true |
| Export | 3,851,897 bytes; export terminal 0, drained; restoration receipt hash bound |
| Owned closure | one saved removal terminal 0, drained; exact original Reverb restored |

[Capture/restoration projections](evidence/capture-and-restoration.json) bind the
export at `B/b4-planck-normal-trace-01/export/trace.pftrace` to SHA-256
`1ad105ec94d7bb85277158f69e4614c3ee030344fa08b91248a0f66d0afc87cc`.
The original trace was read only for byte count and SHA-256. It is not copied
into Git, parsed or queried. Saved process-before/after identities match:
app PID 29617 / UID 11519 / birth 93743229 / cmdline SHA
`c2d294664fd1cab4d05c8dace6e3bbf4744259e0b77c39293ea76834350337d4`,
SurfaceFlinger PID 1068 / UID 1000 / birth 2128, clock ticks 100. These are
recorded identity facts, not trace-derived metrics or a performance conclusion.

[Ordinary-navigation projections](evidence/ordinary-navigation.json) retain the
two-cycle/four-input method, fresh context hashes and the selected warm Home
image binding. The recorded method has 0.5-second quiet periods around each
input, structural guards and saved screenshots, with no full APK hashing
between inputs. This archive did not calculate timing, select trace frames or
run any metric/comparison queries. Warmup is separate from the four inputs.

[Fit/cleanup projections](evidence/fit-and-cleanup.json) bind fresh owned state,
warm Settings/Back and closure. Reverb task 37175, activity 49513882, window
94c2496 is restored. All 14 semantic cleanup checks in the exact original
[root postcheck receipt](evidence/root-postchecks.json) were independently
recomputed from the saved before/after records. Its SHA-256 is
`eb629dcc8a4dffa82ed3f87a7457b2ca5769095f1d62a955d152aa5eb178149f`.
The raw QA registry hash differs: `raw_qa_registry_sha256_equal=false` and
`raw_whole_dump_preservation_claimed=false` remain intact. Semantic registry
equality is not raw-dump equality.

## Root visual review and release

The exact original [root visual report](evidence/root-visual-review.json),
2,462 bytes, SHA-256
`b53944fa1bc15557bef2d09befc96e816f50143c86c4bd6c4079f09a9356ccac`,
records all four actual-input images individually viewed after stop,
restoration and task closure, without a phone requery. Their byte counts and
hashes all match the saved images.

**Root observed Settings then Home in both cycles:** readable Theme,
Permissions and separated Provider labels; expected Android selection and
Start on Home. Root reports no Start, credential, Apply or foreign-sheet input;
the existing Reverb background sheet remained external and untouched. This
archive lane did not view images or inspect UI. Visual findings and semantic
navigation verification are explicitly root-attributed.

[Root handoff attribution](evidence/history-and-handoff.json) retains navigation
session 281474976710657 / chunk 7111 and close session 281474976710662 / chunk
7123 as reported terminal 0 and drained. It also records claim `780b7` released,
actual yield 25337, and no root USB UI/job/profiler/restoration debts. The original
root reports separately confirm final claim release, yield and cleanup.

## Historical flags, integrity and limits

The source runtime-pending template remains `UNBOUND_NOT_RUNTIME_ADMISSION`,
with its original false admission/navigation/performance flags. Navigation's
original `semantic_review_pending=true` remains unchanged beside the later
root report's `semantic_navigation_verified=true`. Original readiness-pending,
capture-active and restoration-settlement-pending snapshots also remain
historical; later receipts record completion. Known exit-1 absence observations
are preserved, not relabeled as exit 0. No uncertain operation was replayed.

[Integrity checks](integrity.json) cover committed preparation bindings,
capture/config/export/restoration hashes, context pins, saved action terminals,
image bindings and scoped cleanup comparisons. [source-manifest.json](source-manifest.json)
binds 85 original files totaling 16,389,034 bytes; all selected source hashes
remained stable on a second read. [manifest.json](manifest.json) hashes every
archive payload file except itself. Only the two compact public root reports
are copied verbatim; other evidence is allowlisted projection or hash-only.

No raw private UI/device dumps, screenshots, APKs or trace bytes are committed.
No device/ADB/UI/process-control calls, protected-PID inspection/existence/signals,
broad process scans, reruns, builds, runtime/deadline caps or shared RD edits were
performed. Recorded identity and preservation checks are point samples, not
continuous isolation, private-data/migration qualification or kernel process-birth
proof. Performance acceptance remains false; full100 and Planck's trace-analysis
work are excluded. Main, prior archives and other worktrees are unchanged.

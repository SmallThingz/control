# USB lookup observer active diagnostic — actual attempt 01

The actual **9b752d1c… observer / f23305fa… target** run completed **2 JUnit tests
in 147.619 seconds**, shell exit 0 and empty stderr. Root's **14/14** public
post-comparisons are true. The final instrumentation fields report task
**37134** cleanup complete. These execution results do not establish acceptable
performance: **all three p95 overrun limits fail**.

| Active workload | Cycles | p95 overrun ms (limit ≤0) | p99 overrun ms (limit ≤16.666667) |
| --- | ---: | ---: | ---: |
| Navigation | 100 | 35.696122 — fails | 44.709916 — fails |
| Settings edit | 100 | 9.217706 — fails | 14.240383 — within |
| Theme draft | 100 | 10.007280 — fails | 23.475171 — fails |

The retained strict report is **`qualification: insufficient`**. Its empty
`issues`/`failures` arrays and terminal exit 0 describe structural analysis;
they do not override the failed numerical budgets. The run is an unpaired
observer diagnostic: no baseline comparison, speedup, causal attribution,
campaign slot, production acceptance or performance acceptance is claimed.

- [Public receipt](public-receipt.json), [raw-host receipt bindings](receipt-sources.json), and [initial inventory](source-inventory.json).
- [Runtime terminal](receipts/terminal.json), [root reconciliation](receipts/root-reconciliation.json), [after observation](receipts/after.json), and [unknown-before-instrumentation receipt](receipts/instrument.unknown.json).
- [Typed JUnit extract](junit-extract.json): exact start/pass pairs for `fixedModesRejectFiltersAndKeepSnapshotAccounting` and `retainedPhysicalAppWorkloadV3`, `OK (2 tests)`, final instrumentation code −1. The [host extraction source](extract_host_metadata.py) selects transcript fields; it does not decode metric chunks.
- [Single decode terminal](receipts/decode/terminal.json), [retrieval](receipts/exports/retrieval.json), [summary](receipts/exports/summary.json), and [additional exact receipt bindings](export-receipt-sources.json).
- [Original strict result](receipts/analysis/result.json), SHA256 **730e9ce7a1882f475fcae81bb01a0c332540a9249f907e76b7e4ec68c03d365d**, 19844 bytes; [analysis terminal](receipts/analysis/terminal.json).
- [Separate label correction](receipts/analysis/report-label-correction.json), SHA256 **6b33d3c6411365012d9f7c0d58ed12315c960078a9d9770c7f6138c0f87c4cb4**: the rule originates in `analyze_recordings.compare_block`. Original result bytes and numerical rules are unchanged; [follow-up binding](report-label-correction-source.json) does not rewrite either earlier inventory.
- [Actual observer replacement](../adffb568-usb-semantic-observer-update-01/README.md), [offline identity proof](../common-v8-usb-adffb568-proof/README.md), [earlier untraced diagnostic](../e4c20fb-usb-active-diagnostic-01/README.md), and [separate CPU profile](../e4c20fb-usb-active-profile-cpu-01/README.md).

Recorder counts are **4522 records: 2793 frames, 1409 events, 301 snapshots,
and 19 header/begin/end/window records**.
All reported loss/error counters are zero. Global callback accounting retains
**2791 run-owned + 2 unassigned callbacks**; duplicate, unknown-ID and dropped
counts are zero. The two callbacks are not discarded, deduplicated, assigned to
a workload, or used to upgrade eligibility. Their location/cause is not
established by this compact packet.

The [original failed exploratory global assertion](receipts/exploratory-components/lookup-components-attempt-01.failure.json)
and both source versions are retained. The earlier [missing-output status](receipts/exploratory-components/lookup-components-handoff-status.json)
is preserved as history. Subsequently the owner recovered the complete original
[component output](receipts/exploratory-components/lookup-01-components.json),
SHA256 **6be6af7a8d14007f89d368f8a691a60f871bd7704d703a4d2def26aa48bd9d1a**,
95240 bytes, with [terminal receipt](receipts/exploratory-components/lookup-components-attempt-02.terminal.json)
and [recovery validation](receipts/exploratory-components/lookup-components-recovery-validation.json).
Both complete outside-run records explicitly have `run_id:null`; the original
all-frames-in-runs assertion remains false. Only final accounting changed in the
accounted script; no distribution/run-loop change, callback reassignment or
eligibility upgrade is claimed. [Separate recovery bindings](exploratory-component-recovery-sources.json)
preserve this sequence. No values were reconstructed from quick text and no
component calculation was repeated during packaging. Interval correlation
does not isolate predicate cost or establish app-only causality.

Canonical host attempt:
`/mnt/downloads/dev/ai/control/.worktree/e4c20fb-final-rd/.tmp/usb-qa-e4-20261124/active-lookup-diagnostic-01`.
Raw `instrument.stdout` stays there: **4261789 bytes**, SHA256
**40a5dfa280cd6b02409228ec13c23e3ef1b4290c30587ad889f4208446412ca5**.
The decoded records/workload/images stay under
`export-inspection-01/control-perf-export-kqld3xdm/`; full strict output stays at
`strict-analysis-lookup-9b417-01/strict-attempt.json` (**292815 bytes**, SHA256
**871123298e98bb0abe1d77cec18769c006b814ed275b108696e05a93ac76b84a**).
Their sizes/hashes are in the [second source inventory](export-source-inventory.json)
and original result. Only small receipts were copied; all five export digests
match the existing retrieval/report/inventory. No new decoding or analysis was
performed during packaging.

Target source **e4c20fb…**, library **e17bec64…**, observer source **adffb568…**,
geometry **1000×1600 / density421 / rotation0 / display0**, frame
**[40,300,1040,1900]** remain bound in the original invocation/profile/fit records.
Root alone operated the device. Public before/after observations are point
samples, not a continuous-isolation claim. Historical failures remain intact.

[Manifest](manifest.json) binds every packet file except itself and the
validation receipt. [Validation](validation.json) records only local archive
consistency from [verify_archive.py](verify_archive.py), not new runtime tests.

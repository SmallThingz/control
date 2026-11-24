# USB lookup observer workload with partial CPU sampling

This separate actual **9b observer / f233 target** workload completed **2 JUnit
tests in 148.022 seconds**, shell exit 0, with **15/15 root post-checks true**
and task **37147** cleanup reported complete. The CPU recorder sampled only
**14.9891 seconds**: **3013 recorded samples, 316 lost kernel samples, zero lost
userspace samples**, and **three trace-property parse errors**. These losses and
errors remain explicit despite recorder exit 0. This is not performance
acceptance, a paired comparison, a campaign slot or a causal app-cost verdict.

## Retained workload and original failures

- [Public receipt](public-receipt.json), [initial host inventory](source-inventory.json), and [exact small receipt bindings](receipt-sources.json).
- [Workload terminal](receipts/active-lookup-profile-cpu-01/terminal.json), [root reconciliation](receipts/active-lookup-profile-cpu-01/root-reconciliation.json), [after observation](receipts/active-lookup-profile-cpu-01/after.json), and [unknown-before-instrumentation receipt](receipts/active-lookup-profile-cpu-01/instrument.unknown.json).
- [Typed JUnit selection](junit-extract.json) and [extraction terminal](junit-extraction-terminal.json): exact start/pass pairs for `fixedModesRejectFiltersAndKeepSnapshotAccounting` and `retainedPhysicalAppWorkloadV3`, `Time: 148.022`, `OK (2 tests)`, and instrumentation code −1. [Extraction source](extract_host_metadata.py) selects fields only; it does not decode metric chunks.
- [Preflight 01 failure](receipts/lookup-cpu-profile-capture-01/preflight-failure.json): the incorrect policy path `/proc/sys/kernel/perf_event_cpu_time_max_percent` failed before recording, phone-directory creation or policy write. It is not relabeled successful.
- [Recorder dispatch](receipts/lookup-cpu-profile-capture-02/record.unknown.json), [recorder terminal](receipts/lookup-cpu-profile-capture-02/record.terminal.json), and [original stderr](receipts/lookup-cpu-profile-capture-02/record.stderr). The command bound phone PID6651, UID11519, exact process name and start ticks91906712 before dispatch. The sampling duration was 15 seconds; `test_runtime_cap:null` remains explicit. This did not cap the full workload.

The recorder terminal is exit 0. The wrapper outcome is separately retained as
**exit 1 / `unexpected_policy_change_no_restore`** in root's reconciliation;
it must not be replaced with the recorder exit. The capture's retained target
identity is a before/dispatch check; this packet does not infer an unrecorded
post-capture process-birth observation.

## Policy mismatch and root's later guarded restoration

| Observation | Max sample rate | CPU time max percent | mlock KiB |
| --- | ---: | ---: | ---: |
| Before | 100000 | 25 | 516 |
| After capture | 4750 | 25 | 516 |
| Fresh root pre-restore | 4750 | 25 | 516 |
| Root restored readback | 100000 | 25 | 516 |
| Root post-workload readback | 100000 | 25 | 516 |

The original [policy comparison](receipts/lookup-cpu-profile-capture-02/policy-preservation.json)
remains **false**. The wrapper expected 5000 for its restoration guard and held
on actual 4750; [root's failure reconciliation](receipts/lookup-cpu-profile-capture-02/root-policy-failure-reconciliation.json)
explicitly leaves the writer unproven. Root then matched a fresh 4750/25/516
observation and performed one guarded restore to **100000**, not 1000000.
The [unknown-before-restore receipt](receipts/lookup-cpu-profile-capture-02/root-policy-restore.unknown.json),
[restore terminal](receipts/lookup-cpu-profile-capture-02/root-policy-restore.terminal.json),
[restored readback](receipts/lookup-cpu-profile-capture-02/root-policy-restored.json),
and [post-workload readback](receipts/lookup-cpu-profile-capture-02/root-policy-after-workload.json)
preserve the sequence. Later restoration does not rewrite the original mismatch.
The archivist performed no restoration or device action.

## Canonical large artifacts stay on RD

Both attempt directories are under
`/mnt/downloads/dev/ai/control/.worktree/e4c20fb-final-rd/.tmp/usb-qa-e4-20261124`.

| Artifact | Bytes | SHA256 |
| --- | ---: | --- |
| `active-lookup-profile-cpu-01/instrument.stdout` | 4261257 | `bbb1d08bb66d25b50031d977ef184e9b7c38874cc039c49461f200950f4a3781` |
| `lookup-cpu-profile-capture-02/perf.data` | 1453743 | `e27313a097f5b38e9a3885790d956373634f5088f8aadd10c871c0924ff03893` |

The [transfer receipt](receipts/lookup-cpu-profile-capture-02/transfer.json) is
exit 0 with empty stderr and matching hash/size. A separate
[transfer-stat reconciliation](receipts/lookup-cpu-profile-capture-02/transfer-stat-reconciliation.json)
preserves the initial guard failure: expected file mode0600, actual0644;
transfer had not begun. Root retained the actual0644 file under its root-owned
0700 parent, as recorded in the [pre-transfer artifact receipt](receipts/lookup-cpu-profile-capture-02/artifact-before-transfer.json).
The archive does not claim the file was0600 or alter its mode. The
[transfer follow-up inventory](transfer-followup-inventory.json) leaves the
initial inventory unchanged and independently binds the existing RD binary.
Neither raw transcript nor CPU binary was copied into this archive.

## Existing host CPU reports

The [report completion receipt](receipts/cpu-reports/completion.json) retains
three exit0 report commands, empty report stderr, unchanged input/tool, no phone
action and no full-workload metric reanalysis. The [source binding](receipts/cpu-reports/source-binding.json)
ties them to the exact transferred CPU artifact. [Report-copy bindings](cpu-report-sources.json)
retain all 14 small dispatch/result/output files without regenerating reports.

The [thread totals](receipts/cpu-reports/thread-totals.stdout) report 54.33% for
the app main thread, 24.78% for RenderThread and 18.61% for ControlPerfWrit within
the captured userspace event counts. These are not percentages of the full test's
elapsed time. The [self-symbol report](receipts/cpu-reports/self-symbols.stdout)
and [main-thread children report](receipts/cpu-reports/main-children.stdout)
remain exact source evidence. Inclusive child values overlap and must not be
summed. This partial interval, losses, parse errors and recorder/observer work
limit attribution; it neither isolates a source predicate's cost nor demonstrates
an app-only bottleneck or speedup. Independent interpretation belongs to the
CPU review, not to this packaging check.

The exact source/profile bindings remain observer **adffb568… / 9b752d1c…**,
target **e4c20fb… / f23305fa…**, library **e17bec64…**, geometry
**1000×1600 / density421 / rotation0 / display0**, frame **[40,300,1040,1900]**.
Public before/after comparisons are point samples, not continuous isolation.
The [untraced lookup diagnostic](../adffb568-usb-active-lookup-diagnostic-01/README.md)
and [earlier a78 CPU profile](../e4c20fb-usb-active-profile-cpu-01/README.md)
remain separate attempts; timings and samples are not merged into a baseline.

[Manifest](manifest.json) binds stored files except itself and the
[archive validation](validation.json). The [verifier](verify_archive.py) checks
local evidence consistency only. No workload, recorder, report generation,
metric decoding, performance analysis, build or device operation was rerun
during packaging. Root owns the qualification document, unchanged here.

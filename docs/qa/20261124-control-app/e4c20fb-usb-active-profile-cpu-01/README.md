# USB e4 active workload with partial CPU sampling

This separate profiled diagnostic completed **two JUnit tests in 154.739 s**,
with **15/15 root reconciliation checks true** and owned task **37096** cleaned.
The CPU recorder captured **14.983 s**, reporting **3,317 recorded samples**, **347
lost kernel samples**, and **three trace-property parse errors**. These original
limitations remain explicit despite recorder exit0. This is partial sampled
attribution, **not a causal performance verdict, campaign slot or acceptance**.

## Exact canonical artifacts remain on RD

Both directories are under:

`/mnt/downloads/dev/ai/control/.worktree/e4c20fb-final-rd/.tmp/usb-qa-e4-20261124`

| Canonical artifact | Bytes | SHA256 |
| --- | ---: | --- |
| `active-profile-cpu-01/instrument.stdout` | 4,230,371 | `36cb123e7f04ed23c7af2470c9e4efc571c76cd53f0a71246e1ab912082e535f` |
| `cpu-profile-capture-01/perf.data` | 1,621,703 | `2e044cdf1f4f25dfb30e77f99ae318f736411be48b09040f97288a314b5d299c` |

Neither large payload was copied to cloud. The
[source inventories](source-inventories.json) bind the initial 16 workload files and
34 CPU-capture files by size/hash/mode. This archive copies only **34 initial small text
reports/receipts, 51,146 bytes total**, plus one separately indexed 87-byte
post-workload policy follow-up; the large payloads and report-help output
remain canonical on RD. [Receipt bindings](receipt-sources.json) list every
copied absolute source path and exact hash.

The [public receipt](public-receipt.json) binds target f233/e4, observer a78,
library e17, helper8ad24562, driverd52cda78 and the fixed1000x1600/421dpi/rot0/display0
profile. [JUnit extraction](junit-extract.json) selects the original named status
pairs, summary and final cleanup fields without decoding metric chunks.
The [terminal](receipts/workload/terminal.json) is known shell exit0 with empty
errors and one launch consumed. [Root reconciliation](receipts/workload/root-reconciliation.json)
retains the complete15-check result. Stderr for instrumentation is empty; recorder
stderr is separate and remains nonempty.

The two passing cases are
`ControlPhysicalPerfTest.fixedModesRejectFiltersAndKeepSnapshotAccounting` and
`ControlPhysicalPerfTest.retainedPhysicalAppWorkloadV3`. The raw stream contains
`OK (2 tests)`, `Time: 154.739` and instrumentation terminal-1. The profiling plan
retains `full_workload_preserved:true`, a 15-second sampling window and
`test_runtime_cap:null`; the recorder duration is not an instrumentation timeout.

## Preserved identity failure and one recording

The [original preflight failure](receipts/cpu-profile/preflight-failure-01.json)
remains **not_dispatched**. The preserved
[identity reconciliation](receipts/cpu-profile/identity-preflight-reconcile.json)
shows the exact QA process name followed by normal NUL padding. Root corrected
the assertion to accept the exact first argument with exclusively NUL padding;
it did not admit extra arguments. This preceded the recorder dispatch and is
not relabeled as a successful original check or a recorder retry.

The one [recorder unknown receipt](receipts/cpu-profile/record.unknown.json)
records target phone PID **27678**, UID **11519**, process start ticks **91636221**,
`cpu-cycles:u`, frequency400, DWARF8192, and duration15. The
[terminal](receipts/cpu-profile/record.terminal.json) is exit0, retry disallowed.
[Before](receipts/cpu-profile/target-before.json) and
[after](receipts/cpu-profile/target-after.json) target identities are byte-equal,
including process birth, name and device/boot/transport identity. These are
retained phone observations; the archivist queried or signaled no process.

[Recorder stderr](receipts/cpu-profile/record.stderr) retains all three
`Error parsing trace property: Not a number: false` messages and the explicit
347 kernel / 0 userspace lost-sample report. Exit0 does not remove those errors/losses
or establish complete sampling of the workload.

## Sampling policy changed, then root restored it

| Observation | Max sample rate | CPU time max percent | mlock KiB |
| --- | ---: | ---: | ---: |
| [Before](receipts/cpu-profile/policy-before.json) | 100000 | 25 | 516 |
| [After](receipts/cpu-profile/policy-after.json) | 5000 | 25 | 516 |
| [Fresh pre-restore](receipts/cpu-profile/policy-pre-restore.json) | 5000 | 25 | 516 |
| [Restored readback](receipts/cpu-profile/policy-restored.json) | 100000 | 25 | 516 |
| [Later post-workload read](receipts/cpu-profile/policy-after-workload.json) | 100000 | 25 | 516 |

The original after-vs-before comparison is **false** and remains preserved in
[observations](observations.json). Root first observed the same current 5000 value,
then performed one scoped restore to 100000 with
[unknown-before-dispatch](receipts/cpu-profile/policy-restore.unknown.json) and
[exit0 terminal](receipts/cpu-profile/policy-restore.terminal.json) receipts.
The restored readback equals the original before sample. The other 25/516 fields
remain unchanged. The separately retained [follow-up binding](followup-source.json)
records root's later fresh post-workload read, still equal to the original policy;
the initial source inventory is unchanged. No restoration, retry or policy change was performed for this
archive, and the later restored result does not rewrite the original changed state.

## Captured attribution and limits

The retained [thread totals](receipts/cpu-profile/thread-totals.stdout),
[self-symbol report](receipts/cpu-profile/self-symbols.stdout) and
[main-thread children report](receipts/cpu-profile/main-children.stdout) show
substantial captured test lookup/accessibility traversal and recorder work.
In the main-thread children report, `ControlPhysicalPerfTest.find` has 69.21%
inclusive child overhead and `findIn` 68.56%. These overlapping inclusive values
must not be summed or interpreted as independent shares of end-to-end app cost.

This sampled 15-second interval covers only part of the 154.739-second test. Lost
samples, trace-property errors, recorder effects, selected userspace CPU events,
thread scope and inclusive attribution limit interpretation. The reports do not
establish that a lookup is the causal production bottleneck or predict a benefit
from changing it. No source change, new profiling, symbol-report regeneration or
performance reanalysis was performed by this archive.

The [first untraced diagnostic](../e4c20fb-usb-active-diagnostic-01/README.md)
remains a separate attempt. Its timings/counters are not merged with this profiled
run or used as a paired baseline. No campaign slot or qualification is assigned.
Root owns the main qualification document, unchanged here.

[Archive validation](archive-validation.json) checks only stored byte hashes,
JSON/result consistency, original failure, lost/error counts and restoration
history. The [bounded host extraction source](extract_host_metadata.py) and
[local verifier](verify_archive.py) are retained; neither was used to rerun a
helper, recorder, test, build or device action.

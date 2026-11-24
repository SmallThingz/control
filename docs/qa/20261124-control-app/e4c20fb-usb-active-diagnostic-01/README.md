# USB e4 active diagnostic: completed workload, no acceptance

The actual candidate-only USB `perf-active` diagnostic completed **two named
JUnit tests in 153.668 s**, with **19/19 root reconciliation checks true** and
owned task **37084** cleaned. The existing component report records all
**100 navigation + 100 edit + 100 theme cycles**, with **301 snapshots**.
This is a diagnostic completion record: **no campaign slot, baseline comparison,
paired metric eligibility or performance/production acceptance** is established.

## Canonical evidence stays on RD

Canonical attempt:

`/mnt/downloads/dev/ai/control/.worktree/e4c20fb-final-rd/.tmp/usb-qa-e4-20261124/active-diagnostic-01`

Its `instrument.stdout` is **4,228,059 bytes**, SHA256
`814280c82b54a79aebfced6c6e907913ac82d9e01ef0c97c6e05dd6a0ff9a503`.
It was streamed and hashed on the RD host, **not copied to cloud**. Stderr is
zero bytes, SHA256
`e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855`.
The [top-level source inventory](source-inventory.json) binds all 16 direct
attempt files; it is not a recursive copy of later decode directories.

Only four small exact receipts are copied (**19,792 bytes total**):

| Receipt | SHA256 |
| --- | --- |
| [Terminal](receipts/terminal.json) | `3e11c6ca52e03ff3d6c655bb200b860a7d5e88855c170c49f2b1301a83f1a088` |
| [Root reconciliation](receipts/root-reconciliation.json) | `f509a3f2e2721cf990b47fa670a45dc12c85251e7afdcbb72aa1d2e43489c118` |
| [Existing retrieval](receipts/retrieval.json) | `2d56dc8eca04e0d5b117a75f43b53f813188497d3561fa06306aeeb4686506c6` |
| [Existing component report](receipts/diagnostic-report.json) | `22a6ee4600b25a08a963840ea354f3e4d526d81477ce790c9be4a7f7792d7951` |

[Receipt source bindings](receipt-sources.json) retain each absolute RD path,
size and hash. [Public metadata](public-receipt.json) binds the exact app,
observer, helper, driver, device and geometry without copying operator admissions.

## Typed JUnit and cleanup evidence

The [typed JUnit extract](junit-extract.json) selects only named status records,
summary lines, final identity/cleanup fields and `perf_capture_finished` from the
original stdout. It preserves source line numbers and typed values. The
[host extraction source](extract_host_metadata.py) documents the selection;
it reads existing host files and never decodes metric chunks or executes a driver.

The exact whole class is `dev.aicore.app.phone.qa.ControlPhysicalPerfTest`:

- `fixedModesRejectFiltersAndKeepSnapshotAccounting`: start then pass.
- `retainedPhysicalAppWorkloadV3`: start then pass.

The stream reports `Time: 153.668`, `OK (2 tests)` and instrumentation terminal
**-1**. The driver reports known shell exit **0**, errors `[]`, a consumed single
launch and `runtime_acceptance: not_assessed_diagnostic_only`. Final flags report
complete workload/functional work, closed recorder/tasks, complete owned cleanup
and unchanged IME selection. ACTIVE has `idle_status: not_scheduled`; this is not
connected-idle evidence. JUnit duration is not a latency budget or performance pass.

The exact artifact tuple is target **f233/e4**, observer **a78/dd3080**, library
**e17**, standalone helper **8ad24562**, diagnostic driver **d52cda78**. Full hashes
are retained in public metadata and the typed final identity. The physical tuple
is **1000 x 1600 / 421 dpi / rotation0 / display0**, bounds **[40,300,1040,1900]**.
Root's 19 checks include device/target/observer/production endpoint equality,
focus/IME/external Activity fingerprint preservation, named JUnit completion,
cleanup and recorder/workload completion. These are root-retained checks and
point observations, not continuous isolation or private-data preservation proof.

## Existing decode and component report

The existing decode is retained on RD at:

`/mnt/downloads/dev/ai/control/.worktree/e4c20fb-final-rd/.tmp/usb-qa-e4-20261124/active-diagnostic-01/export-inspection-01/control-perf-export-ztlabr98`

The retrieval receipt records **five complete exports**, `absent: []`, with exact
sizes/hashes for records, summary, workload and two images. None of those payloads
is copied or retrieved again here. Kuhn owns decoding/analysis; this archive
preserves his existing component report unchanged.

That report records **4,217 records / 2,488 frames / 1,409 events / 301 snapshots**,
zero reported loss/error counters, drain/sync completion, zero remaining listeners
and one window attachment/detachment. Global callback IDs have no repeated,
unknown, dropped or unattributed frames. All nine raw-accounting checks are true.
All eight component blocks report no issues/exceptions and zero unsupported
frames. The three fixed-work blocks each report exactly 100 completed cycles.

For traceability, the existing report's single-candidate active observations are:

| Block | Frames | Miss fraction | p95 overrun (ms) |
| --- | ---: | ---: | ---: |
| Navigation | 430 | 50.465% | 39.831921 |
| Edit | 1,082 | 26.155% | 8.560276 |
| Theme | 965 | 39.482% | 26.509042 |

These are reported diagnostic observations, not recomputed by this archivist or
judged against a baseline/budget. No deduplication, source, analyzer policy or
acceptance rule was changed for this archive.

The original strict attempt remains **insufficient**, with its sole issue
`unsupported floating window contract`. The full **283,533-byte** receipt stays
on RD as `export-inspection-01/strict-attempt.json`, SHA256
`53eef60794ec0b9b017d1f3e74310857f8e08e50bc2c78e3651ec4b6319f9b74`.
Its path/hash/issues are preserved in public metadata and the component report.
Clean component results do not rewrite that original outcome; compatibility
extension review remains separate. The report also leaves presentation,
all-owned-window, retired-owner, thermal, cold-start, real-IME and connected-idle
proofs false or unestablished. The visible workload is not whole-product readiness.

[Archive validation](archive-validation.json) verifies receipt hashes, typed
extracts and agreement between already-retained reports. No metric decode,
helper/test/build/device rerun, process scan, signal or screenshot transfer occurs.
No campaign slot is created. Root owns the qualification document, left untouched.
Related evidence: [physical IME](../e4c20fb-usb-physical-ime-01/README.md),
[observer proof](../common-v8-usb-dd3080-proof/README.md) and
[observer replacement](../e4c20fb-usb-physical-observer-update-01/README.md).

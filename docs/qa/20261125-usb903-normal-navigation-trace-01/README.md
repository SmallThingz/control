# Actual USB903 normal navigation and first trace

Host-only archive of root's completed fresh fit02, two normal navigation cycles,
owned Perfetto capture, restoration, and exact-task closure. Root viewed the UI;
this archiver only read retained host files and verified archive byte hashes.
No replay, device action, test run, trace parsing, or performance analysis was
performed. **Planck owns analysis; this archive makes no performance acceptance.**

## Actual sequence

| Stage | Retained outcome |
| --- | --- |
| Fresh fit02 | Root viewed Home -> Settings -> Home. Task37273, activity211638400, windowfca25a4, UID11519, display0, bounds[40,300,1040,1900], density421, rotation0. |
| First trace start | `normal-nav-perfetto-01/start.json`: known exit1, drained; EACCES opening the config under `/data/local/tmp`. No PID acknowledgment/capture; the subsequent retained query reports zero sessions. |
| Corrected config/start | Config moved to documented `/data/misc/perfetto-configs/control-normal-nav-903-20261125-02.pbtxt`. Ready acknowledgment exit0; owned Android capture PID20632, UID2000, birth92863374. |
| Navigation | Two cycles / four ordinary display0 inputs; all action terminals exit0. Root reviewed all four captured images as Settings, Home, Settings, Home. |
| Method | Exact structural guards and 500ms quiet before/after inputs. Full APK hashing outside inputs, not between them. No file-size or duration stop; 16MiB is the service buffer allocation. No claim of lossless capture. |
| Pre-capture identity | App PID19222 / UID11519 / birth92850527; SurfaceFlinger PID1068 / UID1000 / birth2128; CLK_TCK100. These are retained Android identities, not live host-process inspection. |
| Stop/restoration | Root freshly verified owned capture identity before TERM; retained stop result records process absent, zero sessions, raw property string `false`, and traced/traced_probes/traced_relay all `stopped`. |
| Close | Exact owned task closed; target/observer/focus/IME/external-activity samples and scoped public guards restored. Caller AllDoc windowfba4891/task37256 restored. |
| Lease release | Root reported expired-lease `INVALID_ARGUMENT`. This is retained as a tool error, not converted to true/false; no separate release receipt was in the named evidence files. |
| Final state | Root reported no active job, capture, UI, or global debt. No fresh live-state inspection was performed by the archiver. |

The source `root-normal-navigation-diagnostic-01.py` is copied unchanged,
SHA256 `fa527126e293e6cbe671f1661bcfced3dc6e2f2f06e02d2612073f929892a087`.
It uses the unchanged source pins recorded in [source-bindings.json](source-bindings.json):
launcher723f5a12, continuationfe8995c7, driver86fb2372, helper7aff386d,
enginef6f85f45, reader6ef7fbb5. App903/observer06 bindings remain those of the
[source preparation](../20261125-bd555-observer06-trace-fit-prep-02/RUN.md)
at commit `da0c59dd2149515066e4dab8c5ef142913e9568f`.

## Config provenance and original flags

The authoritative corrected-path evidence is
`normal-nav-corrected-config-02/sha.stdout` and
`normal-nav-perfetto-02/config-sha.stdout`. Both contain:

```text
477c21f0911a54aee1548f357b0789830b37729d6495a2b93aa5a83ce7ac29d0  /data/misc/perfetto-configs/control-normal-nav-903-20261125-02.pbtxt
```

The nested `ready.json:config.readback_sha256_stdout` still names the OLD
`/data/local/tmp/control-normal-nav-903-20261125-01.pbtxt`. It is preserved
verbatim and does **not** prove the corrected path. The failed start and correction
are separate stages, not a rewritten successful first attempt.

All original `false`/`pending` flags are preserved, including structural
fit/onboarding flags, `semantic_review_pending=true`,
`analysis_pending=true`, and `performance_acceptance=false`.
The historical ready receipt's `capture_active=true` also remains untouched;
later stop evidence establishes closure. Root's actual read states are attributed
separately in [root-observations.json](root-observations.json).
The fit helper's `/dev/tty` output remains acknowledgment-only; shell success is
not XML or semantic proof. Closure does not claim private-data preservation.

## Retention and archive integrity

RD base:

```text
/mnt/downloads/dev/ai/control/.worktree/e4c20fb-final-rd/.tmp/usb-qa-e4-20261124
```

Raw trace remains at
`normal-nav-perfetto-stop-02/trace.pftrace`: **4,191,465 bytes**, SHA256
`21b6e6be204524b98581477cdb994bb39e13776e5e16bfe274bf0bdc46ff44e8`.
Private PNGs, full queries, contexts, raw projections and private baselines also
remain RD. No originals were modified. Planck's analysis directory is excluded
from this archive.

The four `receipts-*.json` files store **136 original UTF-8 files as JSON strings**.
Decoding each value recovers its exact original bytes; all 136 hashes matched the
[evidence index](evidence-index.json), which covers 325 source evidence files.
Two small source files were also copied and byte-verified.
This packaging keeps originals intact without exporting private screenshots or
trace contents.

[method-reduced.json](method-reduced.json) removes the private context while
retaining method fields and original context hashes.
[guard-closure-reduced.json](guard-closure-reduced.json) preserves the eight
navigation structural snapshots and scoped restoration comparisons.
[query-reduced.json](query-reduced.json) retains the zero-session lines with
their source hashes. [archive-integrity.json](archive-integrity.json) and
`SHA256SUMS` describe host file verification only, not functional tests or trace
findings. This is a completed-evidence archive, not an invocation packet.

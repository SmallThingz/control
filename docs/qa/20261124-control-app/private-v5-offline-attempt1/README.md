# Private-v5 offline attempt 1: failed empty-history fixture

This actual run **FAILED: one test, one failure**, in **3.387 seconds**. It used
discovery QA app `9beca481…` and private-v5 observer `2e323147…`, built from
`ce6206d93a65c3150607fbf825df0044e23b64b8`. The existing offline selection expected
empty browser history, but the retained QA fixture already contained one public
example visit. This is an evidenced fixture-state mismatch; an app rendering bug
is not established. The failure is not relabeled as a pass and history was not
cleared to conceal it.

## Exact failed record

[device-offline-stdout.txt.gz](device-offline-stdout.txt.gz) decodes exactly to
**20,142 bytes**, SHA-256
`9e21377b7910ae2ad897e8fd2037c1f88bd4fb7c530f46a9d7eff92a50a4821e`.
[device-offline-summary.json](device-offline-summary.json) preserves `passed=false`:
JUnit success, absence-of-failure and batch-completion checks are false; runner
cleanup, primary-sample equality and production-process-sample equality are true.
All six check values independently reproduce from the raw and full receipts.

[device-offline-receipts.json](device-offline-receipts.json) preserves all seven
original phone JSON objects, including exact install and instrumentation argv:

```text
runner: app.smallthingz.control.uiqa.cloud.test/dev.aicore.app.phone.qa.ControlPrivateDisplayRunner
class: dev.aicore.app.phone.qa.ControlOfflineAppFlowTest
method: providerDraftsRequestsIntegrationsAndBrowserTabs
controlqa_mode: offline
controlqa_contract: control-normal-app-v1
```

The invocation binds app source `0948e62a0f6edccc3f3e08d0c52c616c10986b26`, library
`b264272fba049b51ff157d997f3599c96a60fcba`, exact app/test APK hashes and
`disableAnalytics=true`. Here the command's observer-source label is correctly
`ce6206d`; the earlier normal-resume command-label correction is a separate record.
[run-offline-discovery-v5.py.txt](run-offline-discovery-v5.py.txt) preserves the
exact public collector supplied by the coordinator, without executing it during
archive work. Shared build, signer, ABI and compiled evidence remain in the
[private-v5 bundle](../private-v5/README.md).

Provider-draft/Undo, request-dependency/Undo and opted-out integration phases
precede the failure. On the first `emptyBrowser` check, the test throws:

```text
java.lang.AssertionError: Missing visible semantic TEXT: rc_browser_history_empty
```

The stack names `ControlOfflineAppFlowTest.emptyBrowser`, and the final report is
`FAILURES!!!` / `Tests run: 1, Failures: 1`. The outer command's exit 0 and
`INSTRUMENTATION_CODE: -1` do not override that JUnit failure. Later browser-tab
checks and `offline_batch_completed` did not complete.

## Existing-history evidence and data preservation

[history-precondition-observation.json](history-precondition-observation.json)
contains metadata only: **one history entry**, keys `title` and `url`, and
`known_example_urls=[true]`. No title or URL value is included. Its QA browser
XML hash is
`0b2c79490a5e8b52964ae0faa0bbd2f091d95df98a57e3949a45c8a09a79b30c`.
That hash matches the **213-byte** `phone_browser.xml` in both before/after
snapshots. The coordinator identifies the entry as a retained public visit from
historical network testing. The captured test source at `ce6206d` explicitly
requires `rc_browser_history_empty`; its hash matches the archived build inputs.
The saved history therefore contradicts the executed empty-history expectation.

All five captured QA preference files are byte-identical before and after.
There was no history reset in this archive work, and the coordinator explicitly
preserved the existing history rather than clearing it. New explicit selections
for existing-history fixtures are being arranged while preserving the original
empty-history tests. **Those new selections have no execution evidence in this
bundle** and were not yet executed at the coordinator's supplied checkpoint.

## Cleanup, sampling and remaining limits

The runner reports one owned Activity and release of private display **292**,
with phase sequences 1–11. The before/after IME/focus fingerprints and production
process identity match across **5.689 seconds**. These are point observations;
primary isolation remains unestablished. No external post-run display-292
inventory is included. The external display-291 observation belongs to the
separate successful normal-resume attempt and is not reused as this run's proof.

[verification.json](verification.json) records the independent raw/summary,
history-hash and executed-source checks. [manifest.json](manifest.json) binds
all five original files, authored records and README; gzip decoding reproduces
the original transcript exactly. The failed local sources remain unchanged.

This result does not explain or fix the earlier private-v4 normal-resume failure.
It supplies no floating-window, performance, active-recovery or production
acceptance. This documentation work made no app-source change, phone call,
build, data reset or device test rerun.

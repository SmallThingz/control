# Final v8 IME attempt 1: blocked before launch

**PRELAUNCH FAILED** at `q.snapshot(app_sha)` with
`qa_recovery.Failure: package_uid_unresolved`. The exact
[preflight traceback](preflight-failure.txt) is **953 bytes**, SHA-256
`38c104f59ee7cd837acc2bb6397b21c0042c7990dd806433af5db48356d9caa4`.
It is copied byte-for-byte from the coordinator's retained file; no collector
was rerun. There is **no JUnit invocation/result, IME interaction or launch
qualification** from this attempt. No numeric outer exit was supplied.

The coordinator reports that this attempt performed **no install, launch or
input**. A fresh exact-package investigation returned only test package
`app.smallthingz.control.uiqa.cloud.test`, UID **10710**, from package-list
output; exact QA `pm path` returned exit **1** with empty output. Root reports
the QA app externally removed since the last-known **18:00 UTC** observation
and is investigating. The underlying command transcripts were subsequently
supplied in the separate [new-install packet](../final-673-new-install-onboarding/README.md).
The traceback establishes unresolved UID, not who removed the package or why.

Root subsequently reports a **new normal installation at 18:19 UTC** of exact
QA `43960d5946cdb8fbf075b6f62ca3d0ebb3fa34d2e2a61f1dce95595416243628`,
new UID **10716**, empty QA files, absent QA service and equal sampled production
process/listeners. Those installation/launch receipts are now reviewed in that
separate packet: portrait task **8818** exhibits a **blocking oversized
Continue-only onboarding layout**, confirmed by root's first and settled visual
reviews. Onboarding remains incomplete, no Continue/notification-prompt input
occurred, and no successful cleanup is established. This is separate from the
earlier prelaunch UID-resolution failure; source cause is pending investigation.

The previous UID **10709** update/fit/private-v6/v8 contract records remain
historical to that prior installation. **No migration continuity or runtime
pass transfers to UID 10716**, even with identical APK bytes. Actual endpoint,
IME, performance and active recovery gates remain open. The old v8 contract's
primary-sample mismatch remains a separate unexplained result.

[manifest.json](manifest.json) binds the exact traceback and this authored
coordinator-attributed account. This archive performed no phone interaction,
installation, launch, build, credential capture or private-data export.

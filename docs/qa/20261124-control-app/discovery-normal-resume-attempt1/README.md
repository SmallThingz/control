# Discovery candidate: private-v4 normal-resume attempt 1 FAILED

This actual device attempt paired QA app
`9beca4817e478905cc541a1e2905eee2cf16d45b8aff810d25f121223067b499`
with the existing private-v4 observer
`cb2aa0ed89354fbf7586daf718d7f32cba7b5c21c608ffc697d001bff896511b`.
Selection was `dev.aicore.app.phone.qa.ControlNormalAppResumeTest`, method
`postOnboardingDraftRecreationAndPreferencePersistence`, contract
`control-normal-app-v1`, QA UID **10709**, owned display **290**. The transcript
binds operator app source `0948e62a0f6edccc3f3e08d0c52c616c10986b26` and library
`b264272fba049b51ff157d997f3599c96a60fcba`; the reused observer's source is
separately documented in the [candidate provenance](../discovery-candidate/README.md).

## Preserved failure

[normal-resume-attempt1.txt.gz](normal-resume-attempt1.txt.gz) losslessly archives
the **21,831-byte** raw transcript. Its decoded SHA-256 is
`b3f948d01a87f96b97dc51b1c970c3cc438b6b33de7f45312dca4a1f7fc40813`.
[normal-resume-attempt1-result.json](normal-resume-attempt1-result.json) is the
unchanged original result, SHA-256
`1facecc22e0ce8f86fc3e8df8ca0f281100bb9f5a74c7c517d4e566e66c6abfb`.

The initial launch/preconditions and first recreation reach inherited-window,
post-create and resume verification. After the second
`preserved_window_retired_for_recreation` phase (sequence 12), the runner throws:

```text
java.lang.IllegalStateException: Activity creation outside admitted QA display
```

The stack originates in `ControlPrivateDisplayRunner.callActivityOnCreate`
during `ActivityThread.handleRelaunchActivity`. Terminal output includes
`INSTRUMENTATION_STATUS_CODE: -2` and
`INSTRUMENTATION_RESULT: shortMsg=Process crashed.` There is **no JUnit pass,
batch-complete phase or display-release cleanup receipt**. The outer command's
exit 0 and `INSTRUMENTATION_CODE: 0` do not make the test pass. The original
result correctly retains `functional_checks_passed=false`, failed recreation,
saved-preference and release checks, and `primary_isolation=not_established`.
Equal before/after IME and focused-window samples remain point observations.

## Later reconciliation, not a cause or cleanup receipt

The coordinator subsequently reported that **display 290 was absent from both
current ActivityManager and WindowManager state**. This later absence does not
replace the missing in-run cleanup receipt or establish when/how it disappeared.

The coordinator identified **task 8794** as launcher-originated by
`com.miui.home`, `MAIN` / `LAUNCHER`, flags **`0x10200000`**. The harness launch
flags are **`0x18800000`**. That task was left untouched. These observations do
**not** establish that task 8794 caused the exception. The raw failure does not
distinguish the admission guard's poisoned-state and display-ownership branches;
the cause remains under source investigation.

These reconciliation facts are the coordinator's report accompanying the archive
request; supporting AM/WM/task dumps are not among the two local attempt files.
They are not presented as independently collected evidence from this archive.
The coordinator also reports no provider token entered and no active QA service.

## Integrity and scope

[manifest.json](manifest.json) binds both original paths, original bytes/hashes,
and archived bytes/hashes; decompressing the raw member reproduces the original
exactly. It also hashes this README and excludes itself. Source files remain at
`.tmp/control-discovery-candidate/device/`; no failed evidence was overwritten.

The separate [inactive update](../discovery-inactive-update/README.md) passes its
12 metadata/file checks. That does not qualify this failed normal-resume run,
the prospective fresh-process floating runner, active recovery, performance or
production readiness. This documentation work performed no phone operation,
build, test rerun or app-source change.

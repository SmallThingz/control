# Performance baseline and common-observer artifact evidence

This archive contains completed build, source, signing, symbolic-compatibility
and bounded baseline functional-test receipts. It contains **no APK binaries
or device performance measurements**.
Signed APKs and R8 maps remain in the task-owned staging directories identified
by `verification.json`; their public hashes and sizes are recorded here.

## Baseline application and v1 test

Baseline build `058abc651e8f94963518fcfb81737105f26b9cac` uses application base
`f84da2f3a432728ebb53bb46bb119f8fff24e973` and the unchanged old library pin
`2ad480784da8e6a7724d1081d09b28a095fd9783`. It includes the documented QA
packaging/endpoint-isolation adaptation; it is not an unmodified upstream APK.
The frozen adaptation document and exact production-path diff are archived.
The diff SHA-256 is
`a28bf0dadeb1cef57ab16e37afbd16a5d34d9db8f3dbf056155b2af5233321b0`.
That diff is unchanged across the v1, v2 and v3 harness build bases: later
candidate production fixes were not imported into the baseline through these syncs.

The completed log records **BUILD SUCCESSFUL in 8m 33s**, 124 actionable tasks.
`baseline-build-result.json.gz` records exit 0 and `source_unchanged=true`.
All **528 recorded build inputs** independently match commit `058abc6`.
The separate **35-file harness manifest** describes copied QA inputs from
`a957f65`; its combined digest is independently reproduced. These are different
input inventories, not competing counts. The build selection was the QA app
and physical test APK; this is not a device or paired-performance pass.

| Signed artifact | SHA-256 | Disposition |
| --- | --- | --- |
| Baseline QA app | `eae025ec3b49f729c2c379504bb19eb20378b7980a0bb61c8dba72f796894c79` | Packaging audit passed |
| v1 physical test | `364e7fa7c9474750ed0849fd7a196fe82628bbab3bb5313b0a85a51ff6653bb9` | Superseded harness; coordinator reports not installed |
| v2 private observer | `03ad221a9f40a255d9552cb8a2cf096cd0de272bdb69c21b526bb97e87dfeb42` | Invalid with current 52e app; coordinator reports not installed |
| v3 private observer | `06c271ba8a985b04c7e646585c80901e232c9263b831467edd23af435b05159d` | Completed build and bounded compatibility checks |
| v3 physical observer | `360d221fed558d0c79c29c5b504a17b4b89cba3f8993a3143bfdb588021de954` | Completed build and bounded compatibility checks |

Independent `apksigner verify` succeeds for all five artifacts with QA certificate
`52e99e059ac6720c9e09ff33766dca5eb90d97cead0ffa3566c60f18c7d01654`.
The baseline app audit passes in **preview** mode for package
`app.smallthingz.control.uiqa.cloud`, version `0.1.0-uiqa.cloud`, code 36,
non-debuggable packaging, public payload and 16 KiB checks. It also binds the app
mapping hash. The v1 app/test pair passes the recorded symbolic ABI check.

The coordinator reports two earlier audit-command configuration errors: first
production signer policy was selected for a QA-signed artifact, then the expected
QA version suffix was omitted. The corrected invocation passed the same signed
app without resigning. These are **CLI configuration errors**, not build,
runtime or device-test failures. Original failing CLI output was not present in
the supplied staging directories; `attempt-dispositions.json` preserves the
reported sequence and this evidence gap instead of inventing raw receipts.

## Common observer v2: preserved incompatibility

The v2 private build completed in 40 seconds with exit 0 and an unchanged-source
receipt. Build base `4e91576f0c57f9c0fe5d4d9db664158706af0361` copied the 35-file
harness snapshot from `216706a29b66c09801cf55b0d55104ffc12ad6e6`.
Its app pairing with the baseline passes symbolic checks, but it defines
**31 classes also defined by the current 52e app**
`34dd5021e819eacdceee5deafc0ba760018063d9764b266a09fbc77b938c53f8`.

The local DEX/mapping review reproduces every collision in
`v2-current-app-collision-review.json.gz`. For example, `Lhy0;` names
`ControlPhysicalPerfTest$$ExternalSyntheticLambda20` in the test and
`smallthingz.ui.components.SwitchFloatMotion` in the app. A baseline-only ABI
pass cannot qualify this mismatched pairing. The v2 artifact remains invalid
for the 52e target; no device failure is inferred because it was not installed.

## Common observer v3: completed artifacts, bounded checks

Test-only namespace fix `d5c8922` led to the v3 builds. Both use baseline build
base `897b0bca204d70ed4ae4f39bd1fc5c2bbfd3cc0b` and the same 35-file harness
snapshot from Control `3a937f877848a4c97b677f7c759a9fc0dd59a75e`.
The private and physical builds have separate terminal exit-0/unchanged-source
receipts, logs, runner manifests, signed identities and test mapping hashes.
Their source revision labels describe the harness, not either target app.
The build target still uses baseline library `2ad`; the new app pin in root's
`3a937f8` does not turn this observer into a b264 application build.

For **each v3 runner**, independently repeated symbolic checks against both the
baseline `eae025ec…` and existing 52e app `34dd5021…` find **zero duplicate
classes and zero missing types, methods or fields**. Each leaves five hidden
framework methods unverified. The compiled 75-type keep rules match the frozen
baseline rules byte-for-byte, SHA-256
`10e2abe6308fb4dc2cf7c2e9420e8cf44a06c779ed31620517313a68ea7515ee`.
The compiled keep rules, TraceReferences inputs and log are preserved.

The completed private/physical original-symbol reviews are also archived.
Each reports **56 target-owned types, 52 method references and 15 field
references** checked against original identities and shared-jar signatures,
with all 31 former root helpers relocated and no default-package test definitions.
Their exact APK, compressed mapping, linkage/model receipt and six original
shared-jar hash bindings were independently verified during archival.
These conclusions apply to the baseline and existing 52e pairings only.
They do not establish access, invocation kind, reflection or execution; see
the [common-observer contract](../COMMON_OBSERVER.md) for the review boundary.
The new b264 toolbar-state repair is published/pinned but its app is
unbuilt and unqualified here; v3 must be checked against that final artifact
before claiming compatibility. No functional, IME, rendering or performance
acceptance follows from any build or symbolic check in this archive.

## Baseline normal resume: functional pass, collector error

The completed CM run used baseline app `eae025ec…` with **v3 private observer
`06c271ba…`**, not the superseded v1 physical test. The transcript verifies both
artifact hashes and the QA certificate. Target app source is `058abc6`, based
on application `f84da2f` and library `2ad4807`; observer source is `3a937f8`,
built at baseline harness base `897b0bc`. Their full, separate identities and
existing receipt bindings are in [device-normal-resume-provenance.json](device-normal-resume-provenance.json).

`ControlNormalAppResumeTest.postOnboardingDraftRecreationAndPreferencePersistence`
**passes one test in 6.541 seconds**, with command exit 0, all 26 ordered phases,
four owned Activities and display **276 released**. The phase interval is uptime
`395593054..395599594`. This explicit post-onboarding fixture verifies synthetic
draft retention across Activity recreation, Undo, and preference Apply
persistence/restoration across Activity relaunches. It does not run the full
fresh-onboarding sequence or establish process-death recovery. The JUnit duration
is not a performance measurement or a paired comparison.

**Primary isolation remains not established.** The valid before snapshot already
shows QA UID 10709 on display 0 and a QA current-focus window. The coordinator
reports that post-correlation incorrectly supplied that same UID as the primary
identity and exited 2. The preserved error is `QA and primary identities must be
distinct`: a collector argument error, not an application failure. The source
`normal-resume-after.json` contains usage-error text, not JSON; its exact bytes
are archived as `device-normal-resume-after-collector-error.txt.gz`.

The valid `device-normal-resume-after-late-unpaired.json.gz` is an unrelated
later point capture with no test interval. It is preserved separately and is
not used to replace the failed post-correlation or claim isolation. The full
test transcript, original before snapshot and explicit functional-pass/metadata-error
summary are also retained. No test was rerun for archival. This functional
baseline result does not qualify performance, IME or the future b264 app.

## Receipt integrity

`manifest.json` records original/stored sizes and SHA-256 hashes. Raw public
metadata and logs are compressed deterministically; frozen Git documents/diffs
record their exact source references. `verification.json`, the collision review,
device provenance and explicitly attributed attempt dispositions are derived receipts.
APK binaries, signature sidecars, full mapping files, private keys and credentials
are not copied here. Mapping hashes and retained paths are recorded instead.
The manifest excludes itself and this README. Historical failed/configuration
attempts remain separate from corrected artifacts and future device evidence.

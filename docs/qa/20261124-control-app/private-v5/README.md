# Private v5: normal-resume diagnostic run

The actual phone run reports **OK (1 test)** in **6.441 seconds**, with all
**six recorded checks passing**, **26 ordered phases**, four owned Activities
and the runner's release receipt for private display **291**. This is a bounded
post-onboarding recreation/preferences test on the unchanged discovery QA app.
It does not establish a fix or cause for the [earlier private-v4 failure](../discovery-normal-resume-attempt1/README.md),
floating UI acceptance, performance, active recovery or production readiness.

## Build identity and preserved provenance correction

Actual observer build source is
**`ce6206d93a65c3150607fbf825df0044e23b64b8`**. All **537 captured input hashes**
in [source-before.json.gz](source-before.json.gz) independently match that commit.
[build-result.json](build-result.json) records exit 0 and unchanged source,
finishing **2026-11-24 15:50:36 UTC**; [build.log.gz](build.log.gz) records
**BUILD SUCCESSFUL in 44s**.

The original `command.json` inside [device-receipts.json](device-receipts.json)
instead records `test_source_revision=babed5deb1cad2d8ae832a43bf00344d220e817f`.
It is preserved unchanged. The separately preserved
[provenance-correction.json](provenance-correction.json) explains that the wrapper
used HEAD after a concurrent documentation commit. Independent Git comparison
confirms that `babed5d` differs from the actual `ce6206d` build only in documentation.
The correction and matching captured build inputs identify `ce6206d` as build
provenance; the original command label is not silently rewritten.

Commit `ce6206d` changes only the private-display test helper and runner to add
admission-failure diagnostics. It changes no production app source. Passing this
later diagnostic run does not prove that its instrumentation changes fixed the
previous failure; additional diagnostics can also change execution timing.

[artifact-identity.json](artifact-identity.json) records signed observer
`2e3231470cf30b0e6c168429db10f80dc4ca77a7aeacc5d0ba99a18328f890f8`,
**820,001 bytes**, and raw build-APK hash `c9e6e74c…`. The retained signed APK
was independently rehashed and its signature reverified during archive work;
the raw build APK was not independently rechecked.
[signer-verification.txt](signer-verification.txt) records the matching v3 signer,
certificate `52e99e059ac6720c9e09ff33766dca5eb90d97cead0ffa3566c60f18c7d01654`.

The app remains discovery QA **`9beca481…`**, app build source
`0948e62a0f6edccc3f3e08d0c52c616c10986b26`, library
`b264272fba049b51ff157d997f3599c96a60fcba`. No app rebuild or app execution bugfix
is established by this test-observer build.

## Exact device evidence

[device-normal-resume-stdout.txt.gz](device-normal-resume-stdout.txt.gz) decodes
to the exact **38,135-byte** raw output, SHA-256
`f448c99441751de094c4cbe6cbcfed5c0c47b536be105edae0332c67d2220e24`.
[device-normal-resume-summary.json](device-normal-resume-summary.json) and all
**seven phone JSON objects** in [device-receipts.json](device-receipts.json) are
unchanged. The envelope includes exact test-install and instrumentation argv:

```text
runner: app.smallthingz.control.uiqa.cloud.test/dev.aicore.app.phone.qa.ControlPrivateDisplayRunner
class: dev.aicore.app.phone.qa.ControlNormalAppResumeTest
method: postOnboardingDraftRecreationAndPreferencePersistence
controlqa_mode: normal-resume
controlqa_contract: control-normal-app-v1
```

The original argv also binds exact app/test hashes, app/library revisions and
`disableAnalytics=true`. [run-private-diagnostic-v5.py.txt](run-private-diagnostic-v5.py.txt)
preserves the exact supplied public collector/invocation source as historical
evidence. Archive work did not execute it. Its local `qa_recovery.py` dependency
hash is recorded after the run in [verification.json](verification.json), not
as a pre-run attestation of device-executed bytes.

Independent parsing confirms the one successful test, phase sequences 1–26,
`normal_recreation_retained_draft`,
`normal_preferences_persisted_across_activity_relaunch`,
`normal_resume_batch_completed`, `owned_display_released=true`, and terminal
`INSTRUMENTATION_CODE: -1`. The six original summary checks reproduce exactly.
The unchanged before/after file samples also preserve all five captured QA
preference files. This does not test real provider credentials or service recovery.

Before/after IME/focus fingerprints and production process identities match over
a **9.861-second** sampling interval. Both QA process samples are empty; that is
compatible with a fresh test process running between them, not continuous
process evidence. **Primary isolation remains unestablished.** The display-291
cleanup assertion is the runner's receipt. A later saved read-only
[external observation](external-cleanup-and-launch-help.jsonl) separately records
`tested_displays=["291"]` and empty `current_test_display_lines` for both
ActivityManager (`activity`) and WindowManager (`window`). It also preserves
selected `am` help output. These are the coordinator's filtered point results;
the full raw inventories, filtering implementation and observation timestamp
are not in this file. No filtering rule or wrapped display identity is
reconstructed here, and no complete task-cleanup claim follows from the empty
lists. Its exact bytes are now included in the manifest and verification receipt.

## Static checks and local-only artifacts

[candidate-abi.json](candidate-abi.json) pairs this exact observer and QA
`9beca481…`, with zero missing types/methods/fields and **five hidden framework
methods unverified**. It checks symbolic DEX presence with superclass/interface
lookup; access, invocation kind, reflection and execution are outside that scope.
No baseline ABI pairing or baseline device pass is claimed in this bundle.

The [generator inventory](shared-abi-generated/inputs.json),
[rules](shared-abi-generated/rules.pro), [TraceReferences rules](shared-abi-generated/trace.pro)
and [diagnostics](shared-abi-generated/trace.log) bind the **75-type** boundary.
The local compiled archive independently matches all **40 named classfiles**
and **four dependency models**. [verification.json](verification.json) preserves
the hashes and attributes of all eight archived XML models, including their
shrinking declarations, with the checks performed during archive work.

[local-artifacts.json](local-artifacts.json) binds the APK/idsig, R8 mapping,
configuration, seeds, usage and
[compiled archive](../../../../.tmp/control-common-private-v5/compiled-models.tar.gz).
The archive contains **57 entries / 48 regular files**, **137,510 bytes**,
SHA-256 `a1b55715f6fda466f548b6b6ccfa2957928d0073d7f298fa33ccbd504e8ae78a`.
Those artifacts remain local and are not copied into Git. No build or device
test was rerun to create this bundle.

## Integrity and limits

[manifest.json](manifest.json) binds every archived original to its source and
stored bytes, including the unmodified provenance correction and command record.
Gzip members reproduce their original bytes exactly. Authored README, verification
and local-artifact inventory files are also hashed; the manifest excludes itself.

The v4 failure remains unresolved, its raw failed output and missing in-run
cleanup receipt intact. A historical event-buffer search with zero matching
events, as reported by the coordinator, does not establish the failure's cause;
that search output is not included among these seven phone receipts. This v5
pass does not qualify the user's floating-window layout, keyboard-origin input,
whole-app behavior, paired performance or production readiness.

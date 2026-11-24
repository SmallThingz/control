# New e4 private observer — exact proof plan

Prepared 2026-11-24 from retained evidence and frozen source. Pascal owns the
new observer build with `rcUiQaRunner=private`. No actual new observer hash has
been received by this review; no linkage/export/Retrace/test/build or device
action has been rerun. This plan is separate from the prospective USB physical
observer and requires no geometry adaptation.

## Fixed target and runtime selection

| Item | Exact binding |
| --- | --- |
| Target APK | `/workspace/control/.tmp/control-final-e4/control-uiqa.apk` |
| Target SHA-256 / bytes | `f23305fa1652303d7d1855ffece459188a9dafc9c168459f54f138badf023c4e` / 34,564,441 |
| App / library freeze | `e4c20fbc9f47c9e24ac130fb42bb85cf97798ed9` / `e17bec64e38a2d4f1758f993dc1199a57b321a1a` |
| Expected instrumentation | `app.smallthingz.control.uiqa.cloud.test/dev.aicore.app.phone.qa.ControlPrivateDisplayRunner` |
| Expected target package | `app.smallthingz.control.uiqa.cloud` |
| Selection | Whole class `dev.aicore.app.phone.qa.ControlNormalAppResumeTest` |
| Its one test method | `postOnboardingDraftRecreationAndPreferencePersistence` |
| Mode / contract | `normal-resume` / `control-normal-app-v1` |
| Private display | Runner opens width 320, helper height 720, density 160, retaining its existing trusted/private/own-focus/no-primary-focus-steal checks. No physical floating-reference arguments. |
| New observer APK, size, hash, signer | Pending actual capture; never substitute private-v5, private-v6 or physical bf76 identity. |

`ControlQaContract` accepts the exact whole class, not a `class#method` selection.
Its exact argument set is `class`, `controlqa_mode`, `controlqa_contract`,
`controlqa_app_sha256`, `controlqa_test_sha256`, `controlqa_source_revision`,
`controlqa_library_revision`, `disableAnalytics`. The app/library markers are
e4/e17; the new observer's actual source/build inventory remains separately bound.
Root's eventual invocation uses the actual new signed observer hash and
`disableAnalytics=true`. This is an interface specification, not a device command.

The test requires completed onboarding, loaded Settings editors, its empty
provider fixture, no pending Apply and agent requests initially disabled. It
exercises draft recreation and preference persistence. This plan neither seeds
those conditions nor bypasses the existing runner/permission/window admission.
Runtime readiness, device ownership, preservation and cleanup stay root-owned.

## What private-v5 can and cannot supply

`docs/qa/20261124-control-app/private-v5/README.md` binds observer
`2e3231470cf30b0e6c168429db10f80dc4ca77a7aeacc5d0ba99a18328f890f8`, source
`ce6206d93a65c3150607fbf825df0044e23b64b8`, to discovery app
`9beca4817e478905cc541a1e2905eee2cf16d45b8aff810d25f121223067b499`.
Its candidate ABI receipt has zero missing symbols and five unverified hidden
framework methods; it is not a new f233 original-symbol proof or a baseline proof.
Its actual normal-resume pass remains historical. Preserve its original command
revision and explicit provenance correction; do not rewrite either.

Frozen Git comparison finds these e4 files unchanged from private-v5:
`ControlPrivateDisplayRunner.java`, `ControlPrivateDisplay.java`,
`ControlNormalAppResumeTest.java`, `ControlNormalAppFlowTest.java` and
`AdmissionRecord.java`. `ControlQaContract.java` adds the two existing-history
selections, and `ControlUiDriver.java` adds their helpers. Other AndroidTest
inventory changes include those new classes and physical geometry fixtures.
Thus unchanged selected test source does not imply an identical observer APK.

The retained v5 and bf76 export receipts have equal source-JAR, target-JAR and
platform-JAR hash sets, and equal generated rules SHA
`10e2abe6308fb4dc2cf7c2e9420e8cf44a06c779ed31620517313a68ea7515ee` (75 kept types).
That comparison reads existing metadata; it does not revalidate JAR bytes or
predict the new build's inventory. Reuse its method, reference hashes and local
originals, not its old acceptance. The earlier private-v4 original-symbol packet
also covers different app/observer hashes and cannot be relabeled.

## Actual evidence requested from Pascal

Direct request queued to Pascal agent `6b05d42f-8880-83ec-a450-8c63eee810ad`,
submission `01a20f63-efa0-73de-ba24-c7deb6524217`, without interrupting the build:

- Actual raw/signed observer paths, byte counts and SHA-256 when available;
  signer verification and decoded manifest/instrumentation target/runner record.
  For f233's existing same-signer contract, the signed test certificate must
  match `52e99e059ac6720c9e09ff33766dca5eb90d97cead0ffa3566c60f18c7d01654`.
- Actual build command/property and successful terminal result, frozen e4/e17
  source association, before/after inventories and unchanged-source result.
- Paired `app/build/outputs/mapping/uiQaAndroidTest/{mapping,configuration}.txt`
  and the applied app-mapping association; raw names/compression may vary.
- All classes under
  `app/build/intermediates/javac/uiQaAndroidTest/compileUiQaAndroidTestJavaWithJavac/classes`.
- Both model directories:
  `app/build/intermediates/lint_report_lint_model/uiQa/generateUiQaLintReportModel`
  and `app/build/intermediates/android_test_lint_model/uiQa/generateUiQaAndroidTestLintModel`.
  Retain `module.xml`, `uiQa.xml`, `uiQa-artifact-libraries.xml` and
  `uiQa-artifact-dependencies.xml` from each.
- Generated ABI inputs/rules/trace evidence if already captured; actual resolved
  dependency hashes. Map matching remote paths to existing local JARs honestly,
  preserving raw records. Do not transfer another JAR tree or app APK.

## Replay once the new artifact and necessary inputs exist

Use a new owned namespace beneath
`.worktree/plugin-discovery-docs-v1/.tmp/`, keyed to the actual private observer
hash. Do not use the USB or accepted bf76 output directories.

1. Validate actual artifact identity, private manifest/runner, source/build
   association and safe captured members. Review all compiled test source inputs,
   implementation imports/reflection/resource constants and namespace collisions;
   limiting execution to one class does not limit the APK's symbolic inventory.
2. Use the existing `qa_shared_abi.generate` procedure with the new compiled classes
   and actual models, or validate an already-captured generation. Require the
   retained app keep surface under the existing strict comparison. Preserve raw
   paths and any derived local path adapter. A mismatch is a concrete finding;
   do not rebuild f233 or weaken its keep gate.
3. Derive a new observer binding from the accepted e4 proof, retaining exact app
   provenance, mapping/configuration and dependency inputs. The authoritative
   templates are under
   `.worktree/plugin-discovery-docs-v1/.tmp/common-v8-e4c20fb-proof/attempt-f23305fa1652303d7d1855ffece459188a9dafc9c168459f54f138badf023c4e/`:
   `bindings.json`, `review.py`, `typed/typed_review.py`,
   `typed/omission_structure.py`, `final-dependencies.json`,
   `assemble_acceptance.py`, `make_binder_adapter.py` and `candidate_inputs.py`.
   Adapt only exact observer identity/provenance and new output paths; these
   scripts currently bind physical bf76 and must not run unchanged.
4. Run the fresh base review once. It checks mapping markers, original JAR
   identities, full-descriptor references, duplicate definitions and APK/DEX
   linkage. Do not also repeat a standalone `qa_shared_abi.py check` if this stage
   supplies the exact candidate/new-private linkage receipt. Require no missing
   types/methods/fields or collisions; retain the hidden-SDK exceptions explicitly.
5. Run the fresh typed inverse and combined omitted-entry review, followed by
   identity assembly against retained e4 dependency evidence. Reuse unchanged
   reader/API/writer/unit controls by their original hashes rather than rerunning
   their suites. The existing typed script compiles its tiny Java reader; no app
   or observer build is part of this replay. Preserve original gap/exit-2 receipts
   and distinguish combined identity from recovered baseline configuration.

The audited base/typed scripts iterate **both baseline and candidate**. Reusing
them unchanged in their proof logic will additionally produce a new private/eae
offline pairing. That is an implementation property of the retained proof, not
an added baseline runtime or performance gate for this f233 normal-resume task.
No candidate-only shortcut has been implemented or qualified here. Deliver the
exact f233/private linkage and identity with explicit scope; the physical campaign
binder is not needed for private normal-resume and must not be invoked.

No app signing/payload audit, app/library tests, old private runtime tests or old
observer proof needs to be rerun. Existing f233, eae, private-v5/v6 and physical
bf76 receipts remain immutable. Record unknown outcomes without automatic retry
or elapsed-compute watchdogs. A future offline pass does not establish private
display isolation, recreate/persistence success, real IME, performance or release
readiness; actual runtime evidence remains separate.

Historical size reference: private-v5 APK 820,001 bytes; its compiled archive
137,510 bytes, containing 40 classes plus eight model XML files. New counts and
sizes must come from the actual packet. Retained large app/JAR payloads are reused
in place; no duplicate payload trees, cache deletion or device actions are needed
to prepare or execute this offline proof.

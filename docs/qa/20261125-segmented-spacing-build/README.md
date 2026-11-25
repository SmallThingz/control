# Segmented spacing candidate: completed build and public audits

Actual Control source is **01be3f8e1f87b9a7668b64a2ab84df34ff406583**, parent `e99027b893339fa7bf0bca0d1e8f4221b2294be9`, with NativeUI **d3aced695a49d193f32edfb9abb21236c5147bfc**. Only `third_party/native-ui/source.json` changed in Control. The library manifest has 926 entries: 924 unchanged, one production padding change, one new two-method Android test file. Pin SHA256 is `16011e05fec174469226d2955b65cdc1e0af19dcd5ab641d385ca47a110ed7fc`.

Root's separately published `344a4d8cbcd2442a01c18047a6e0662c0050a2c9` has the same parent and exact full tree `c9337bf95d05b87da47c21c12d0a5d7edde63723`. It was not built. Original receipts retain **01be3f8e**; [the exact tree comparison](qa/root-duplicate-candidate-comparison.json) does not relabel artifacts. Root subsequently reported publishing the actual source on `codex/segmented-spacing-candidate-20261125`.

RD worktree `R=/mnt/downloads/dev/ai/control/.worktree/segmented-spacing-qa-rd` uses private copied caches and unchanged canonical toolchain/native runtimes. Prior b13, c93 and other protected artifacts remain intact. All build sessions are terminal; the cooperative build claim was released. No device, install or deployment action occurred in this lane.

| Artifact | Bytes | SHA256 |
|---|---:|---|
| Signed QA | 34,568,537 | `3c16ae6ce82fdf32f9edabd7109ec595a19b82168e43e563530c1dae3ca2baaa` |
| Raw QA | 34,550,238 | `22a98f5a93f44c00ded912b4e3801e7047a09bb17c477094fd9fdec62f8586de` |
| Signed release | 34,494,635 | `180c341660e0585853cfb357ffc0391f399822d19717c6341cf2157cd23c48a8` |
| Isolated library test APK | 16,076,509 | `95724a2dab228af444f08f47d24592dd14f8b4a8eab25a212abe5ca09c38409a` |

Canonical paths and hashes are bound in [completed-handoff.json](qa/completed-handoff.json), SHA256 `199ef43f91e08de3fd06aea298924edd9cdb130338dd561295134b1fd11ffb50`:

- QA: `R/.tmp/qa-build-segmented-spacing-20261125/artifacts/control-uiqa-signed.apk`; RAM `/dev/shm/control-segmented-spacing-signing-pascal-v1/.tmp/control-uiqa.apk`.
- Release: `R/.tmp/release-build-segmented-spacing-20261125/artifacts/control-arm64-v8a.apk`.
- Fixture: `R/.tmp/library-androidtest-segmented-spacing-20261125/artifacts/control-nativeui-tests.apk`; RAM `/dev/shm/control-segmented-spacing-library-transfer-pascal-v1/.tmp/control-nativeui-tests.apk`.

Actual validation:

- **57 JVM tests, zero failures/errors/skips**: Settings visit 4, settings import 15, application state 10, draft 21, status 7. These are fresh scoped candidate results, not the earlier b13 count. [Scope and XML hashes](qa/jvm-summary.json).
- QA completed `lintUiQa`, both app and AndroidTest lint-model generation tasks, explicit `compileUiQaAndroidTestJavaWithJavac`, and `assembleUiQa`, with instrumentation opt-in and physical runner selector. [Exact command](qa/qa-command.json).
- Release completed `lintRelease` and `assembleRelease`; current production payload/signature/manifest/mapping/16 KiB checks passed. QA signer is `52e99e059ac6720c9e09ff33766dca5eb90d97cead0ffa3566c60f18c7d01654`; release signer is `7ec1120aabe42899d857c04fe90e24d4586cf3c4201b8a05b5dbcfb4ce49ffea`. No private signing material was transferred.
- QA and release each report **150 warnings, no errors**, with all warning signatures identical to b13 after documented path/line normalization. [QA comparison](qa/lint-baseline-comparison.json), [release comparison](release/lint-baseline-comparison.json).
- Same-run QA mapping, full app configuration, four APP/MAIN model XML files, observed runtime JAR hashes, source inventories and candidate AndroidTest classes/models remain in the immutable RD packet. Archive `packet-transfer.tar.gz`: 1,989,922 bytes, SHA256 `fdf197eaea2398ce05e37ca39e0a536149dd3c73e3a9470b9c832052ae37f345`. [Capture receipt](qa/packet-transfer-receipt.json).
- The 2,004-class NativeUI runtime comparison observed one changed class, `NativeSegmentedStyle.class`; no changed class outside its family. This is an observed byte comparison, including debug metadata, not an assumption. The raw delta's `library_parent` label identifies comparison baseline a0, not d3's direct Git parent 7912; [closeout.json](closeout.json) records that distinction.

The library fixture was assembled with the supported AGP `BaseFlavor.testApplicationId` override via a scoped init script. Production namespace remains `smallthingz.ui`; actual fixture package **and target** are `app.smallthingz.control.nativeui.tests`, runner `androidx.test.runner.AndroidJUnitRunner`. The manifest has `debuggable=true` and no `testOnly` attribute. Public signer SHA256 is `8f5ae8eba6876572b86c6838f395e74402e1b79d1ff2fbef4cc279fa28455825`. [Sealed source/APK/class/manifest receipt](library-test/library-test-apk-receipt.json).

Only these two methods are intended for the separately owned Android run:

```text
smallthingz.ui.components.NativeSegmentedSpacingIntegrationTest#providerKeepsTextInsetsWhenCompactReflowedAndRebound
smallthingz.ui.components.NativeSegmentedSpacingIntegrationTest#themeAlsoKeepsContentReadableAcrossCompactWidths
```

They were **compiled, not executed on Android by this lane**. New candidate AndroidTest classes are not the selected 06 observer. This archive makes no new observer compatibility, manual fit, runtime or performance acceptance claim. Root retains b13 sampling-before-install sequencing.

Original failures remain separate: the fixture build passed, but its wrapper first rejected aapt2's expanded XML namespace; a metadata-only reconciliation then rejected apksigner's `V2 Signer` output label. A second reconciliation passed without rebuilding or re-signing. The initial handoff collector expected a not-yet-created release capture manifest; its failure and metadata-only continuation are retained. Native exchange rejected the empty zipalign log; exact empty bytes were separately reconstructed. The first build-resource release returned `database is locked`; the later release succeeded. No failure was rewritten as a build pass.

[archive-index.json](archive-index.json) binds 86 original RD text receipts. Heavy evidence stays at its recorded RD/RAM locations. The compact RD archive is 77,514 bytes, SHA256 `2d9d8b031898be0fc820fada5e0faac5f6eb875269b32433edc7727669d74a46`. Local additions and all archived bytes are indexed by `manifest.json`; `archive-validation.json` records offline archive consistency checks only.

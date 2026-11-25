# Hidden controller candidate: completed build and public audits

Control **b4d1fae436b01b18ee74a29929b34837977dbbaa** is the direct child of `01be3f8e1f87b9a7668b64a2ab84df34ff406583`. Its only source change is the four-line `renderController()` early return for the immutable disabled external-bridge branch. NativeUI remains **d3aced695a49d193f32edfb9abb21236c5147bfc**, with the same 926-entry source pin, SHA256 `16011e05fec174469226d2955b65cdc1e0af19dcd5ab641d385ca47a110ed7fc`.

The isolated RD worktree is `R=/mnt/downloads/dev/ai/control/.worktree/hidden-controller-qa-rd`. QA evidence is `R/.tmp/qa-build-hidden-controller-20261125`; release evidence is `R/.tmp/release-build-hidden-controller-20261125`. Private cache copies preserve the previous 3c16 worktree and canonical artifacts. All build/signing sessions are terminal, the cooperative build claim is released, and this lane performed no device, install or deployment action.

| Artifact | Bytes | SHA256 |
|---|---:|---|
| Signed QA | 34,552,153 | `1037856f948024f5040f8ac4d6b29741d91a9a0f9b23a49bfbf747bd7a55d2c8` |
| Raw QA | 34,534,326 | `3726a9b842347a07ed026714c157b3dc938c187a490c7a87b3faa5bbe6704739` |
| Signed release | 34,478,251 | `688ddcedce27399bf46c9cc9909d1160778c7f7d392be0e54e5c14efc8bb1daf` |

[The sealed handoff](qa/completed-handoff.json), SHA256 `444fa7017d5d465b47cf098dc3498bd309cb911e3ddda6fe5192d157dd373f49`, binds exact source, toolchain, model, mapping, signing and artifact paths. A public copy is `/workspace/control/.tmp/hidden-controller-build-public/completed-handoff.json`.

- Signed QA: `R/.tmp/qa-build-hidden-controller-20261125/artifacts/control-uiqa-signed.apk`; RAM `/dev/shm/control-hidden-controller-signing-pascal-v1/.tmp/control-uiqa.apk`.
- Signed release: `R/.tmp/release-build-hidden-controller-20261125/artifacts/control-arm64-v8a.apk`.
- QA signer: `52e99e059ac6720c9e09ff33766dca5eb90d97cead0ffa3566c60f18c7d01654`. Release signer: `7ec1120aabe42899d857c04fe90e24d4586cf3c4201b8a05b5dbcfb4ce49ffea`. No private signing material was exported.

Actual validation:

- **57 targeted JVM tests passed**, zero failures/errors/skips: Settings visit 4, import 15, application state 10, draft 21, status 7. [Suite/XML receipts](qa/jvm-summary.json). The earlier 341 source-derived host cases were retained without rerun.
- QA completed the five requested tasks: `lintUiQa`, both APP and AndroidTest lint-model generation tasks, explicit `compileUiQaAndroidTestJavaWithJavac`, and `assembleUiQa`, using instrumentation opt-in and the physical-runner selector. Build duration was 3m13s. [Exact command](qa/qa-command.json).
- Release completed `lintRelease` and `assembleRelease` in 3m42s. Public signature, current payload/manifest audit, mapping pairing and 16 KiB alignment checks passed. [Release source receipt](release/signed-release-source-receipt.json).
- QA and release each have **150 warnings and zero errors**; every normalized warning signature matches 3c16. [QA comparison](qa/lint-baseline-comparison.json), [release comparison](release/lint-baseline-comparison.json).
- Source inventories match before and after. The observed NativeUI runtime has **2,004 classes, zero changed classes**, including debug metadata. [Actual comparison](qa/packet/native-ui-compiled-delta.json). All packaged native `.so` bytes match 3c16. [Native payload comparison](qa/signing/native-payload-preservation.json).
- The ordinary QA Gradle dependency `buildPhoneBridge` did execute three short bridge compilations in the isolated tree. This was not a separate requested native build; the unchanged-byte result above is observed. NativeUI Kotlin compilation came from cache. No NativeUI self-test APK was rebuilt, and no existing Android fixture was installed or changed.

The immutable same-run QA packet remains on RD: `R/.tmp/qa-build-hidden-controller-20261125/packet-transfer.tar.gz`, 1,990,016 bytes, SHA256 `ffe1a1c6727ec91727bee75e5238eb0c1e55ed8aca052decb9a70520fe4938a1`. It retains mapping, full app configuration, APP/MAIN model XML, actual resolved runtime JAR observations, source inventories, and candidate AndroidTest models/classes. Mapping SHA256 is `9b78dfa61b927678bff8fc71c3814e6814960dd58f1faf2b6ab552c1ded1c45a`; configuration SHA256 is `1c2edaea96d4926b5a6498a50702a646ebb9cce43aa4f45a085efd467d54285a`. Actual signed DEX/map ID is `9345f039d75c9ba1291a4d01170c4f834bb348bd344c413ca0628793052719a2`.

The original build wrapper ended **1 after successful Gradle QA** because the collector expected a missing `dispatch.json`. [Original failure](qa/capture-01-failure.json) and [traceback](qa/capture-build.py.log.gz) remain intact. A separately retained continuation reconstructed the dispatch receipt from the actual tool receipt, verified all 36 existing partial-packet files without changing them, completed capture, then ran the authorized release. [Reconciliation](qa/capture-reconciliation.json). No build/test/signature was replayed. The raw packet preserves its original collector field; the sealed handoff separately binds the actual continuation script and reconciliation instead of rewriting that schema.

The retained NativeUI fixture remains `95724a2dab228af444f08f47d24592dd14f8b4a8eab25a212abe5ca09c38409a`, built from **01be3/d3aced**, not b4. Its historical producer failures and reconciliations remain referenced in the handoff and the [previous archive](../20261125-segmented-spacing-build/README.md). Candidate AndroidTest compilation is not a new selected-observer build or compatibility proof.

This archive claims build/signature/payload identity only. It does not claim new observer compatibility, device fit, runtime qualification, performance improvement, or production acceptance. The independent b13 Java02 sampled-wall results are not CPU/frame attribution and are not evidence of a speedup from this patch.

[archive-index.json](archive-index.json) binds 76 original RD files. The compact archive has 77 members, 86,067 bytes, SHA256 `51fc6db4abc28bb3d588b513274c87694196c519f63fafed238c9faccc49d03b`. Large APK/JAR/model/trace artifacts remain at their recorded RD/RAM locations. `manifest.json` binds this public directory; `archive-validation.json` records archive consistency checks only.

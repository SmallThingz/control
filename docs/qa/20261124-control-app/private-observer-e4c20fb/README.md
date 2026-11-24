# Private observer for frozen e4/e17

The isolated private observer assembly passed once, in 2m34s, from Control
`e4c20fbc9f47c9e24ac130fb42bb85cf97798ed9` and NativeUI
`e17bec64e38a2d4f1758f993dc1199a57b321a1a`. The new signed observer is
`2fc8d4c993514f9ad04879a3e6c22752b85c75997812d1c027c0d99a726ce3a1`,
832,289 bytes. Its intended target remains the unchanged signed QA app
`f23305fa1652303d7d1855ffece459188a9dafc9c168459f54f138badf023c4e`.
This record establishes build, artifact and signing identity, not ABI or runtime
acceptance. No phone action occurred.

## Build and preservation

The exact worktree is
`/mnt/downloads/dev/ai/control/.worktree/private-observer-e4c20fb-rd`.
Evidence is under its `.tmp/private-observer-e4c20fb-20261124` directory.
[The raw command/result](rd-receipts/build-result.json) records only
`:app:assembleUiQaAndroidTest`, with `-PrcUiQaInstrumentation=true` and
`-PrcUiQaRunner=private`, the established offline toolchain and canonical runtime
bundles. DC build session `281474976710657` is terminal. Gradle completed at
21:11:45 UTC on 24 November 2026: 85 actionable tasks, 41 executed, 39 cached,
5 up-to-date. Its actual dependency graph required native bridge work in the
new tree; app R8 and AndroidTest compilation were from cache. No JVM-test,
lint, model-generation or library self-target assembly was requested.

All 1,646 Control and 924 NativeUI source hashes remained unchanged. Both source
inventory files have SHA256
`b3f6d47212e9adb8b6800fac11b518a4c5d894408ad6e9a033a7dce2ee7394a4`.
Copied incremental outputs have independent inodes. The former e4 tree, QA,
release, failure and selected bf76 observer inputs were preserved.

The original wrapper exited 1 after successful Gradle completion because its
exact-set preservation comparison also covered the root-owned USB staging
directory. One independent `public-readonly-preflight-v1.py` appeared there.
None of the 536 original protected files changed or disappeared. The original
[failed check](rd-receipts/preservation-check.json) remains intact; a separate
[reconciliation](rd-receipts/preservation-reconciliation.json) records the exact
addition and rechecks every original. [Capture then completed](rd-receipts/capture-terminal.json)
without rerunning Gradle.

## Artifact identity

The raw APK is
`app/build/outputs/apk/androidTest/uiQa/app-uiQa-androidTest.apk` under the new
worktree: 823,929 bytes, SHA256
`68d27d8d465244969ef6cc16608421a490197c0b7182c92a49104a294a9d3190`.
Its exact retained copy and source binding are in [raw-apk.json](rd-receipts/raw-apk.json).
The raw APK is unsigned; its failed signature verification is expected and is
retained in the RD packet.

The signed cloud APK is
`/workspace/control/.tmp/control-private-observer-e4-20261124/control-private-observer.apk`.
[Public verification](signer-verification.txt) proves the existing QA certificate
`52e99e059ac6720c9e09ff33766dca5eb90d97cead0ffa3566c60f18c7d01654`.
No key was generated or exported. [Payload pairing](payload-pairing.json)
preserves every non-signature ZIP entry. Alignment passes.

[The audited manifest](signed-observer-audit.json) declares
`app.smallthingz.control.uiqa.cloud.test`, runner
`dev.aicore.app.phone.qa.ControlPrivateDisplayRunner`, targeting
`app.smallthingz.control.uiqa.cloud`. Minimum/target SDK are 28/37. Debuggable,
shell-profileable, testOnly, handleProfiling and functionalTest flags are false;
the instrumentation declaration identifies its test role. It contains no native
libraries. The separate f233 target was rehashed and its public signer checked.

Signing and public checks passed before an audit metadata export raised a
TypeError: `aapt` emits `sdkVersion`, while the exporter expected
`minSdkVersion`. The [original traceback](sign-driver.log) and separate
[metadata reconciliation](audit-metadata-reconciliation.json) remain. The
correction accepts either tool spelling; it verifies the retained command
results and rehashes payloads without repeating signing or changing a gate.

[R8 pairing](r8-map-pairing.json) binds observer DEX map ID
`bf53c6d19eaf3439593ba14aeb7191c38d367002da36e0bb859ae18904b66674`
to raw test mapping SHA256
`f7241447bb946957bfa84bb91c70f7ed2b3ec0295b9e14114dcc6394ce118802`.
The matching test configuration SHA256 is
`b75759e143d7c2f09a3f31b1f79f965ada989cbc6fc172c955979c5badf59994`.
The app mapping/configuration remain byte-identical to the retained e4 QA run.

## Proof handoff

[The packet receipt](rd-receipts/private-observer-proof-packet-receipt.json) binds
`private-observer-proof-packet.tar.gz` in the RD evidence directory:
2,540,264 bytes, SHA256
`dee54dcd5014a349b3c7b97710a4bb50ed824a7f3255ba75a9b6986f0c7f8804`.
Snapshot SHA256 is
`b3596399402c64a4c8bc39312d292c5e88e38adb99972681aaa6acb7de01776c`;
transfer-manifest SHA256 is
`243cc0460074262cf802a5eff6b5a50c1635bdebf42ae3d8e035da40ea2ac807`.

It preserves 42 compiled AndroidTest classes with `app/build/...` member names,
both four-XML model sets, exact mappings/configurations and generated rules,
source/toolchain/command receipts, and 101 observed model-selected JAR rows.
No selected JAR path was missing. The eight models are explicitly labeled as
unaltered copies from the successful e4 QA recovery, not newly generated
observer models. [Project JAR observations](rd-receipts/proof-packet/project-jar-observations.json)
bind this tree's actual app and NativeUI JAR bytes to the retained identical
payloads. No app APK or JAR payload is duplicated in the packet. No external
ABI generator was run by this build worker.

The intended later selection is the whole
`dev.aicore.app.phone.qa.ControlNormalAppResumeTest` class with
`normal-resume` / `control-normal-app-v1`; it was not executed here. The private
observer, f233 target and historical bf76 proof remain separate identities.
The proof owner takes the archive transfer and subsequent proof; this worker
transferred only the raw observer for signing.

Build coordination used the [resource-sharing skill](/home/a/.agents/skills/resource-sharing/SKILL.md).
The launch claim was released; actual Gradle completion was announced separately.
[The completed handoff](completed-handoff.json) and
[public-file manifest](public-records-manifest.json) bind the retained receipts.

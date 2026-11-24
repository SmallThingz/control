# USB physical observer v4: exact dd3080a build

The isolated physical observer build, capture, signing and public artifact audit
all completed with exit 0. The new signed observer is
`a78a1dfa20f36fe1a28a1cf936b2b5cad0a246265db1aebc7f25ca314bfa3be6`,
832,289 bytes. Its exact source is
`dd3080a48a7a317eb1b7935ba13021ab46a8fe1a`, a direct child of target app source
`e4c20fbc9f47c9e24ac130fb42bb85cf97798ed9`; no cherry-pick or network fetch was
used. NativeUI remains `e17bec64e38a2d4f1758f993dc1199a57b321a1a`.

The observer profile is `external-floating-fresh-v4`, 1000x1600 content pixels,
421 dpi, rotation 0, display 0. Root supplied qualified Home/Settings bounds
[40,300,1040,1900]. This build worker performed no phone operation. The unchanged
signed target is `f23305fa1652303d7d1855ffece459188a9dafc9c168459f54f138badf023c4e`.
This packet establishes build and signing identity; it does not establish ABI,
runtime, IME, performance or production acceptance. Historical bf76 and private
2fc8 artifacts and proofs remain separate and unchanged.

## Build and preservation

The exact worktree is
`/mnt/downloads/dev/ai/control/.worktree/usb-observer-e4-rd`.
Its evidence directory is `.tmp/usb-observer-e4-1000x1600-421-r0-20261124`.
DC session `281474976710658` is terminal, exit 0. Gradle began at 21:50:18 UTC,
finished at 21:52:44 UTC, and reported **BUILD SUCCESSFUL in 2m24s**: 85 actionable
tasks, 39 executed, 41 cached and 5 up-to-date. The driver completed at 21:52:54.
[The command/result](rd-receipts/build-result.json) requests only
`:app:assembleUiQaAndroidTest`, with `-PrcUiQaInstrumentation=true` and
`-PrcUiQaRunner=physical`, offline dependencies and the canonical runtime bundles.

Normal Gradle dependencies compiled native bridge targets in this new tree and
compiled/minified the changed AndroidTest source. App R8 was from cache. No JVM,
lint, model-generation or library self-target test task was requested. No limits,
watchdogs, cache deletions, broad process scans or protected-PID access occurred.
The completed private tree supplied incremental outputs copied with independent
inodes; its outputs were not used as mutable build destinations.

Exactly two files differ from e4: `ControlPhysicalRunner.java` and
`ControlPhysicalFloatingContractTest.java`. [The imported freeze](rd-receipts/observer-freeze.json)
retains their exact hashes, Git pack hash and unchanged protected source hashes.
All **1,646 Control and 924 NativeUI source files** remained unchanged during the
build. Before/after Control inventory SHA256 is
`d6ec6d3000b93c7e1623ab29039742d44ec3b8377539bd553e7d11e073b6d1d6`.
All **716 exact protected historical files** remain unchanged.
[Compiled preservation](rd-receipts/compiled-metrics-contract-perf-preservation.json)
also verifies all 19 protected metrics/contract/performance class files, including
13 metrics classes, against the completed private observer.

The source-export bundle command initially returned exit 128, refusing an empty
bundle. [That failure](source-import/source-export-bundle-failure.json) is preserved.
The successful alternative imported a 12,021-byte exact Git object pack with SHA
`d9ff79c20ad7d69d5195a026a3b2e1e49a5614d5c52e145daa69cc1470737cb6`;
[strict index-pack and clean checkout](rd-receipts/source-import-receipt.json)
both passed. The cooperative launch-claim call returned INVALID_ARGUMENT and
acquired no lease; actual resource observations and build status were sent to
the coordination topic. Neither event is a failed Gradle build or a retry.
Planck's separate host-control results are referenced with observed hashes in
[the handoff references](source-import/planck-handoff-references.json); they were
not rerun by this worker.

## Signed artifact and R8 identity

The raw APK is `app/build/outputs/apk/androidTest/uiQa/app-uiQa-androidTest.apk`
under the worktree: 823,773 bytes, SHA256
`0951fb5b2031308d8ec4de8db6cf9bd12e0ba689ce725cced03f52e973ab68a2`.
Its separate retained copy is named in [raw-apk.json](rd-receipts/raw-apk.json).
Raw signature verification fails as expected for this unsigned input; its actual
result is preserved. The exact raw file was verified during bounded transfer.

The signed APK is
`/workspace/control/.tmp/control-usb-observer-e4-20261124/control-usb-observer.apk`.
[Public signer verification](signer-verification.txt) proves one existing QA signer,
certificate `52e99e059ac6720c9e09ff33766dca5eb90d97cead0ffa3566c60f18c7d01654`.
No signing material was generated or exported. All non-signature ZIP payload
entries match the raw APK, and alignment passes. The separate f233 target was
rehashed and its public signer verified.

[The current audit](signed-observer-audit.json), SHA256
`2a981122915728486a4f47af7acddca74e0e27da72b24efcbeca556b63d2d389`,
separately binds `source_commit=dd3080a` and `target_source_commit=e4c20fb`.
The package is `app.smallthingz.control.uiqa.cloud.test`, runner
`dev.aicore.app.phone.qa.ControlPhysicalRunner`, target
`app.smallthingz.control.uiqa.cloud`, minimum/target SDK 28/37. Debuggable,
testOnly, shell-profileable, handleProfiling and functionalTest flags are false;
there are no native libraries in this observer APK.

[R8 pairing](r8-map-pairing.json) verifies the signed DEX map ID
`b7b4b96132187e63eed630740138dbbea7ab71d1f8497e550ae007d7977db6c5`
against the new test map, SHA256
`34759930f3251c1bad8b9141aa19e4a9504699d6dffe8d8ca4deb6ec8494089c`.
The matching test configuration SHA256 is
`4a9116f17b7167e54b13e9f2fcd4ed42ffd809873931809741409b236d72568d`.
The app mapping/configuration are byte-identical to the successful e4 QA inputs.

## Immutable proof handoff

[The packet receipt](rd-receipts/usb-observer-proof-packet-receipt.json) binds
`usb-observer-proof-packet.tar.gz` in the RD evidence directory: 2,559,898 bytes,
SHA256 `c85e4fda439ca343431b5185f6c7509391bd05f7aca1b7e1bb7d750721b6d81e`.
Snapshot SHA256 is
`1331a7f209ea4954b2dddf3cbfe5e7995d1c8839db95377621ef3111dff073a1`;
transfer-manifest SHA256 is
`42ae7d1a56dc1837d8c83cb910bd5a2ce8bbc38b64913ce671e6892fa47e05bd`.
Capture session `281474976710676` completed with exit 0; cloud signing session
`7321` completed with exit 0.

The packet contains 42 current compiled AndroidTest classes with original
`app/build/...` member names, eight exact retained e4 QA model XMLs, current
mapping/configuration and generated rules, source and toolchain receipts, and
101 stable observations of model-selected JAR paths. No selected path is missing.
Models explicitly retain their successful e4 QA origin and paths; no generation
task or external ABI generator was run. Actual current app/NativeUI JAR hashes
are compared with retained payloads. No APK or JAR payload is included in the
packet. Halley owns its transfer and both candidate/baseline proof; this worker
does not substitute the old bf76/2fc8 acceptance for the new artifact.

[The completed handoff](completed-handoff.json) and
[public-file manifest](public-records-manifest.json) bind the compact public
receipts. Full source inventories, mappings, classes and model payloads remain in
the immutable RD packet; this documentation does not duplicate those trees.
Build coordination followed the [resource-sharing skill](/home/a/.agents/skills/resource-sharing/SKILL.md).

## Archive verification and later evidence

The producer archive was committed as `aaaed359164440ec6fc4e2ae604c11bd8f4fb086`.
A later cloud-only archive check confirmed all 43 indexed receipt files still
match their retained originals and all 45 original archive files are tracked.
No build, signing, device operation or test was repeated. The separate proof and
replacement archives are referenced, without copying them, in
[the runtime coverage note](COVERAGE.md). [Verification](archive-validation.json)
records the exact files and source bindings checked at this follow-up.

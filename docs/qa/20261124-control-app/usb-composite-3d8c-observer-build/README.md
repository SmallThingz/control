# Composite USB observer build

Exact observer source `3d8c0c57e83ab33636f6cac4164e55d814f6aa90`, parent
`adffb568dc02518e9e5538bf7fd04a9063756d4e`, built, captured, signed, and passed
the public artifact audit. All four stages exited0. No device action, runtime,
ABI-proof, performance, or campaign acceptance is claimed by this producer.

- Signed observer: `06fcdc3421bffbac24b8e434a33c5d3f2c23f0bec83feb21c8e4d9c8d869c03c`, 836,385 bytes.
- Gradle raw APK: `1894d3e1e3e615bf2b415892e5e589b6e4fee8e99f17b3053b9b9480fef93066`, 825,849 bytes.
- Certificate: `52e99e059ac6720c9e09ff33766dca5eb90d97cead0ffa3566c60f18c7d01654`.
- Build: 23:28:44 to 23:32:28 UTC, 2026-11-24; driver terminal0 at 23:32:38.

[Completed handoff](rd/completed-handoff.json) binds the canonical RD artifacts
and exact public audit bytes. The build worktree is
`/mnt/downloads/dev/ai/control/.worktree/usb-composite-observer-rd`;
its evidence namespace is `.tmp/usb-composite-observer-20261124`.
The signed APK is `artifacts/control-usb-observer-signed.apk`, and the public
audit directory is `signing/` within that namespace.

The producer build target remains Control e4 / NativeUI e17 / signed f233.
The separately requested proof candidate is Control fa370c / NativeUI a0 /
signed e047, with baseline eae. These identities are explicitly separate in
the handoff. The raw audit's target source and e17 library are not relabeled
as the prospective F1 test target.

## Build and preservation

Only `:app:assembleUiQaAndroidTest` was requested, with
`-PrcUiQaInstrumentation=true -PrcUiQaRunner=physical`.
[The actual command](rd/build-result.json) records the existing JDK21, SDK37
environment, offline dependency reuse, and unchanged canonical tunnel bundles.
Normal Gradle dependencies compiled the native bridge and AndroidTest Java;
app R8 reused its cache. No JVM, lint, model-generation, release, or device
test task was added. Cache copies used independent inodes, without hardlinks.

The exact source delta is one `ControlPhysicalPerfTest.java`, SHA256
`7b662335bf7ed10d5eb927e5467efd29b7e13cc5656e6cccc8e9640631aaf634`.
Its reviewed retained host result `646dc57a...` reports 93 positive passes and
eight compiled mutation rejections. Independent source/host review
`f92de62e...` is bound by [observer-freeze.json](rd/observer-freeze.json).
Those host fixtures were not rerun and do not establish Android performance.

[Preservation checks](rd/preservation-check.json) verify 1,646 tracked source
files, 924 pinned library files, and 772 exact prior evidence paths unchanged.
[All 13 compiled metrics classes](rd/compiled-metrics-preservation.json) match
their parent bytes, with both inventory hashes
`84c0e7a895152e4dd102a2bacbd41b2249cf3a0e6dc50124ea21d40dffaa529b`.
Five PerfTest-family classfiles differ, including debug line metadata effects;
those intentional changes are explicitly listed. No claim that every former
protected class is unchanged is made for the new compiled output.

## Captured inputs and signed audit

The immutable packet contains 73 verified members, including the complete
44-class compiled inventory, test mapping/configuration, source inventories,
eight retained model origins, and 101 current model-selected JAR observations.
The model XML bytes retain their exact successful e4 QA origins; no model
regeneration or JAR payload download was performed.

[Packet receipt](rd/usb-observer-proof-packet-receipt.json):
`usb-observer-proof-packet.tar.gz`, 2,582,478 bytes,
SHA256 `3992ef863017cea4ea138ddabc6c2d0ca2bb2c484a3d1a43e00a01acd754940a`.
Full APKs, packet, JARs and class payloads remain RD; this archive contains
only compact public receipts and the executed scripts.

[Signed audit](signing/signed-observer-audit.json) verifies one 52e signer,
`ControlPhysicalRunner`, package `app.smallthingz.control.uiqa.cloud.test`,
target package `app.smallthingz.control.uiqa.cloud`, minimum SDK28/target37,
testOnly=false, debuggable=false, and no native libraries or credential assets.
The source-bound profile remains 1000x1600, density421, rotation0, display0.
All non-signature APK payloads match the Gradle raw APK.
[Actual raw/signed DEX pairing](signing/signed-r8-pairing.json) matches map ID
`09914f2deb78f4c300f09f378749098c76592a2afd1c4afba36f9a267aabb153`.

The existing signing key stayed on cloud. Temporary signing bytes were kept
in RAM-backed `.tmp`; canonical signed bytes and public metadata were then
uploaded and independently rehashed on RD. Raw receipt paths remain intact.

Heisenberg owns fresh TraceReferences export and two-app identity proof for
this observer against F1 and baseline. Existing 9b acceptance is not reused.
No new observer installation, runtime improvement, frame-budget pass, or
paired campaign is implied; root alone owns device operations.

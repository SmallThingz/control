> Update: signing continuity is restored and the a02 payload is installed. See [actual update evidence](../20261127-signing-continuity/README.md). Earlier blocked statements below are retained historical evidence.

# Control idle-memory QA

81 distinct test cases qualify app `a02f62e21132c87c972e9cd089e8e00f9475df09` and shared UI `8c1a9127b2c6f2cccf8a47e67dbd99fbc7f51921`: 78 existing app/shared/framework cases carried forward through [source and compiled-byte equivalence](receipts/a02-byte-equivalence-summary.json), plus three native tests actually executed at a02. No old tests were repeated for curation. The a02 ARM64 producer, normal Android release and actual signed ordinary release completed successfully. [Final release status and runtime limits](release-status.json).

| Coverage | Passing cases | Evidence |
| --- | ---: | --- |
| App JVM regressions, including idle-worker lifetime | 58 | [suite counts](receipts/unit-summary.json), [build receipt](receipts/qualified-build.json) |
| Actual pure noise generation, retirement and read/observe boundary helper | 14 | [JUnit log](logs/pure-noise-14.log) |
| Browser preview ownership, callbacks and replacement | 3 | [mixed LEGACY run](logs/legacy-mixed-six.log) |
| Noise, mark and icon trim/recovery | 3 | [NATIVE run](logs/native-graphics-three.log) |
| Native completed-reply expiry and reservation ownership | 3 | [actual host run](logs/native-host-three.log), [receipt](receipts/native-host-three.json) |

The mixed LEGACY run executed six cases with one noise-recovery failure. All three browser cases passed. Its two passing mark/icon cases are counted only once, with the three graphics cases subsequently passing together under NATIVE (3.782 seconds). Earlier 11-case pure runs and the diagnostic are not added to the total. [Machine-readable summary](qa-summary.json).

## What the checks establish

Idle workers retain independent serial/FIFO ownership and existing shutdown behavior, while idle threads may expire after 15 seconds. Tests cover idle restart, active-work preservation, graceful queued cleanup and shutdownNow interruption/rejection.

Browser trim removes preview references from the cache's UI owners while preserving keyed cards, view identity/order, selection, labels and callbacks. Shared published bitmaps are never recycled; normal updates can publish a replacement preview.

Noise release drops the singleton tile, cached shaders and every registered drawable Paint shader. Actual draw requests recovery and all 1,048,576 generated pixels match before/after. Pure tests cover retired queued/in-flight work and the null-read/observe/re-read completion boundary. Mark window hiding clears its bitmap/Canvas; redraw retains geometry. Icon setVisible(false) clears its mask/Canvas; redraw retains fit, tint, alpha and RTL state. These are ownership and recovery checks, not a full screenshot or installed-device visual-parity qualification.

Native cleanup uses the existing live-session sweep and the submission cache’s own clock. Three [regressions](sources/idle_prune.rs) verify retained replies at299s and release at300s without a new submission, zero empty-map capacity, unexpired replay and in-flight reservation preservation, and no cleanup on unavailable/backward clock readings. No timer or thread was added. The [two-production-file patch](sources/native-idle.patch) and [source review](receipts/native-source-review.json) preserve the source-review stage’s original pending-test wording; subsequent host and ARM receipts establish execution.

Global grain release requires all same-process windows hidden, including service overlays; a single Activity pause/stop or focus loss is insufficient. Root owns process UI-hidden admission and the known-overlay guard. Per-drawable visibility forwarding is required for icon trimming. Published display lists may retain pixels until renderer retirement.

## Memory figures and limits

[Baseline](baseline-summary.json): 86 malloced bitmaps / 8,877 kB, Graphics PSS 5,468 kB, one Activity, 659 Views and zero WebViews. Background state was not independently verified. This is the installed **before** observation; no after-change memory measurement exists in this packet.

The source allocates one shared 1024×1024 ARGB_8888 grain tile: **4 MiB nominal pixels**, plus a transient 64 KiB generation strip. It is not a full-size bitmap per view. The separate 64×64 brand-grain resource would be 16 KiB at ARGB_8888; its decoded runtime config was not measured. Marks retain dimension-dependent ARGB_8888 rasters; icons retain ALPHA_8 masks.

The browser preview LRU has an **up-to-4 MiB allocationByteCount budget**. This is a capacity, not an observed allocation; the baseline had zero WebViews. The native reply cache has an **8 MiB accounting cap**, including reservations/entry charges; it is not an observed retained payload or measured saving. Expired completed ownership is now released during ordinary polling, while live/pending ownership remains. Grain, preview and native cache limits are **not additive PSS savings**. Native heap, Graphics, framework resource caches and display-list lifetime require actual runtime measurement; no 75 MB attribution or reclaimed-byte claim is made.

## Preserved failures and resolution

- [Initial build](logs/build-heap-failure.log): Kotlin compilation failed with Java heap exhaustion at a configured 1 GiB. [Subsequent qualification](logs/qualified-build.log) completed successfully. The failed receipt is retained.
- [Release01 failure](logs/release-heap-failure.log): an unexpected native-ui compile exhausted the768MiB Java heap. The failed release omitted the qualification’s nonincremental setting; the [effective compiler-mode difference](receipts/release-compiler-mode-limit.json) is proven, but the exact Gradle invalidation fingerprint is not recorded. [Separate1536MiB recompilation](receipts/release-recompile.json) passed; [fixture byte equivalence](receipts/fixture-byte-equivalence.json) retained the prior qualification. No OS OOM-counter delta was attributed to this failure.
- [Initial fixture attempt](logs/fixture-disk-failure.log): six setup failures after native-runtime/font extraction ran out of disk space, despite LEGACY mode. This did not exercise the assertions.
- [LEGACY mixed run](logs/legacy-mixed-six.log): recovery timed out. [Diagnostic trace](logs/legacy-alpha-trace.log) shows a valid bound/seed but Paint alpha 0 both before and after setColor(BLACK), while color is ff000000. The grain guard therefore skipped generation; replacement started=false. The [diagnostic failure](logs/legacy-alpha-diagnostic.log), including its queued-runnable note, is preserved.
- The same three graphics tests then passed under SDK36 **NATIVE**. Comparison of the staged sources confirms only class name, graphics annotation and comments differ; assertions were not weakened and no manual recovery prepare was added. Root restored the required native assets for that run; assets are not included here.

The [first signing attempt](receipts/a02-sign-preflight-failure.json) failed public preflight before signing or private access: its protected-input verifier rejected the existing build-intermediates symlink. The [correction review](receipts/a02-sign-preflight-correction.json) authorizes exactly **785 qualified compiled-input aliases**, with no other protected-input aliases; the old consumer and failed signer remain frozen. Public verification replay passed with988 frozen public descriptors. The review imported no signer module and accessed no private material. A separately prepared corrected run then produced the successful signing receipts above; the original failure is retained.

## Actual native and signed release evidence

The canonical three-target ARM64 recipe completed with terminal0 in **80.736 seconds**, producing fresh phone-bridge, phone-files and phone-run outputs. Independent [artifact review](receipts/native-arm-artifact-review.json) joined all41 declared inputs to a02 committed blobs/current bytes, verified all three ELF64 AArch64 outputs and each LOAD segment’s16KiB alignment, and confirmed historical4473 outputs/receipts unchanged. This is static artifact verification, not execution on a device; ELF alignment alone does not certify APK ZIP-entry alignment. [Producer log](logs/native-arm-build.log) and [input receipt](receipts/native-arm-source.json).

The [normal a02 release terminal](receipts/a02-release-terminal.json) is successful. Its [release output](receipts/a02-release-output.json) binds the unsigned APK to all three fresh a02 JNI hashes and the shared8c1 pin. Native compilation happened in the preceding producer; the Android consumer correctly records native_compilation_executed=false. These successful build/artifact checks are not extra cases in the81-test count.

The [actual signing terminal](receipts/a02-sign-terminal.json) records exit0 and **ACTUAL_SIGNED_ORDINARY_RELEASE_AUDITS_PASS**. The [signed release receipt](receipts/a02-signed-release.json) binds source a02/shared8c1, the fresh native members, R8 mapping and manifest. The [production audit](receipts/a02-signed-release-audit.json) passed signature, ordinary manifest, absence of bootstrap credential assets and16KiB packaging checks. Both [unsigned](receipts/a02-unsigned-parents.json) and [signed](receipts/a02-signed-parents.json) parent audits passed; their scope does not prove member access, reflection, API availability, runtime class loading or startup. Build/sign/audit results are additional evidence, not extra tests in the81 count.

- Signed APK: **35,772,755 bytes**, SHA256 `fd3083bdeeeb390419ed3d0072fd0fed8d3be76615a23a5ad8efc987056c43a4`.
- Original release receipt: **9,205 bytes**, SHA256 `2c7c17673504503eeadee8f8633c4f063bd3f85d249b73e36758cbb8fe28f6b7`; the staged copy normalizes paths and has its own manifest hash.
- Public signer certificate SHA256: `3866bc43d3dd58bc0cfa9c716a93aaa6f34abdfaa7315a3b924079397d1decfe`. The existing key was used; no key was generated or replaced. No key material or APK is included here.

[Release status](release-status.json) retains the **known prior Package Manager signature rejection and unresolved production signing continuity**. This successful cloud signature does not establish installed-package update compatibility. No new installation, device rendering parity, post-change dumpsys or measured RAM improvement is claimed. The signed artifact was not published by the recorded signing run.

## Packet scope

`sources/` contains small actual fixture and pure/worker source snapshots. `receipts/` and `logs/` preserve selected outcomes, including failures. Local execution-path prefixes in logs/receipts are replaced with named placeholders; [manifest](manifest.json) records original and staged hashes. The baseline is an allowlisted numeric summary. No credentials, raw private process dump, APK, keys, compiled class inventory, dependency archive or native assets are included.

No tests, builds, device actions or product-repository edits were performed during curation. Root may review and copy this final packet into repository QA documentation. The signed-release receipts establish cloud artifact qualification; they do not establish installation compatibility or post-change RAM improvement.

# Semantic lookup USB observer: producer evidence

Exact observer source `adffb568dc02518e9e5538bf7fd04a9063756d4e` built, signed and passed its public artifact audit. Its direct parent is `dd3080a48a7a317eb1b7935ba13021ab46a8fe1a`; the only source change is ControlPhysicalPerfTest.java (`3d46e187977a15039999dec942a086839ec2e47f38a74f42687a6a216ffd3524`). Target app source remains `e4c20fbc9f47c9e24ac130fb42bb85cf97798ed9`, signed target f23305fa1652303d7d1855ffece459188a9dafc9c168459f54f138badf023c4e, library `e17bec64e38a2d4f1758f993dc1199a57b321a1a`.

This archive contains small producer receipts and scripts only. APKs, compiled classes, models, mapping payloads and the full packet remain at their recorded locations. It does not duplicate the source-review, identity-proof, installation or runtime archives.

## Build and capture

R is `/mnt/downloads/dev/ai/control/.worktree/usb-lookup-observer-rd`.
E is `R/.tmp/usb-lookup-observer-20261124`.

The [exact command](rd/build-command.json) requested only `:app:assembleUiQaAndroidTest` with `-PrcUiQaInstrumentation=true -PrcUiQaRunner=physical`, offline dependencies and the existing canonical runtime bundles. Its normal dependency graph ran without added JVM/lint/model-generation tasks, caps, watchdogs or device actions. Gradle passed in 3m: 38 tasks executed, 42 from cache, 5 up-to-date. Build, driver, capture and signing each exited 0. The build ran 22:34:36–22:37:37 UTC on 2026-11-24; driver finished 22:37:40.

The [preservation receipt](rd/preservation-check.json) verifies 1,646 Control and 924 library source files unchanged and 726 old exact input files preserved. [Metrics preservation](rd/compiled-metrics-preservation.json) proves all 13 ControlPerfMetrics class names and bytes identical to the parent and source SHA `1a48573b8f0c51318f9b4f3cceeb53e382780e9c160e81525811232322cc851e` unchanged. The new observer has **44 compiled classes**, observed dynamically. PerfTest and its Gate/ChunkOutput inner classes changed; SemanticNode and SemanticSnapshot are new. Old 19-class canonical evidence preservation is separate from new-class equality.

Eight resolved XML models retain exact successful e4 QA origins and paths; 101 actual model-selected JAR rows were hashed. No model-generation task or matching JAR payload duplication was requested. The app map/config remained identical to retained e4 QA. New test map/config and raw/signed DEX map pairing are captured in the packet and [R8 receipt](public/r8-map-pairing.json).

## Exact artifacts

| Artifact | Bytes | SHA256 |
|---|---:|---|
| Raw observer | 825325 | b9ccd98b2a9ea546feffe871b1e54dab1d036089c630d91b845492a5d054cee5 |
| Signed observer | 832289 | 9b752d1cc2ad53cd0ec13a736d34eb35631da5462e5b267c3be1a68c88ba6f6f |
| RD packet | 2575044 | 0be96b6a886b2898f7ba15e0272e1cb9c3534f649e56cd3f39dc85e5ef63d56e |
| Test mapping, raw | 1499063 | d1730cfbaf99e454a32b92e2ef7c298bc8fabcb72d46bd40bff9639560064110 |
| Test configuration, raw | 4120 | 055a517eb5caf30c35ae89c2dfc350d7f426a1ee5dd28d67c65f403746ae5727 |

The raw APK is `E/artifacts/control-usb-observer-gradle.apk`; signed APK is `E/artifacts/control-usb-observer-signed.apk`. Public audit files are under `E/signing`. The immutable packet is `E/usb-observer-proof-packet.tar.gz`, with manifest SHA `ee1c8f2c573acf80cd7f885b1b61e3c799b3ef607236493e709fbbbd9f8f6a1b` and snapshot SHA `ecf232ebf26a4f890459ab5bd26dee508631e727ab4d465b98c55029220d3092`. Full paths and associations are in the [completed handoff](public/completed-handoff.json).

The [signed audit](public/signed-observer-audit.json) SHA is `3a8e694093670b1ef0f23102c8ef05e16bd375aa095b62c3c625147792ed2838`. One signer is certificate `52e99e059ac6720c9e09ff33766dca5eb90d97cead0ffa3566c60f18c7d01654`; no private signing material was exported. Physical runner, cloud test package/target, minSDK28/targetSDK37, false testOnly/debuggable/profileable/functional flags and unchanged non-signature ZIP payloads passed. Geometry remains external-floating-fresh-v4, 1000×1600 / 421dpi / rotation0 / display0. Actual DEX map ID is `a1b512c2d2fd0aceb39cdcc6589c8418fc95f36ecfe09dddc9f2cd63d50e778a`.

## Coverage and remaining qualification

Producer source controls reported 51 positive checks and six rejected mutants, all compiling successfully; exact result SHA `91943c4ade91d46faab5fd3ea73d540e798a3d1719089d283953d79aafb1fda7`. Independent frozen host review SHA `406652fed5bea3ce0f75ddb33c30ef4311d3f3f2ce8dc71d78bce353206f4781` found the source acceptable for the authorized build. Their source evidence is separately retained by Planck in commit a270421fa99defc9a28aefda99eb5e035061178f and the review in c5a8043. They were not rerun here.

Host doubles do not establish Android accessibility-provider equivalence or speedup. This producer did not execute the new observer on Android, run a performance campaign, or repeat app JVM/lint tests. Old a78 recordings/acceptance cannot establish the changed observer's runtime behavior. Heisenberg owns fresh two-app symbol/ABI proof; this receipt does not assert its result. Actual Android functionality, workload fidelity and strict performance gates require separately bound fresh evidence. Original failures and old a78 provenance remain unchanged. No production acceptance or deployment is claimed.

## Archive validation

86 offline archive consistency checks passed; no test/build was rerun. Initial staging excluded this new directory because the owned checkout is sparse; exact-directory `git add --sparse` resolved that condition. The ordinary whitespace check reports only terminal blank lines in the two exact executed producer scripts. Those raw script bytes and hashes are preserved, with the findings in [the packaging receipt](packaging-staging-receipt.json).

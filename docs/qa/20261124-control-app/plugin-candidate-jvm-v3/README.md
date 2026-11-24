# Plugin candidate JVM v3: 621 tests pass

The retained run passes **621 tests in 88 suites**, **zero failures, errors or
skips**, exit **0**, with unchanged source
**`a758641ebf5b6fbd88d5f0d5a0e8a3d5a04691ff`** after the post-call fix.

[Source inventory](unit-source.json.gz) records **477 main/JVM/build-configuration
inputs**, all independently matched to that commit, starting **2026-11-24
17:01:41.867521 UTC**. [Result](unit-result.json) records completion at
**17:02:36.819941 UTC**. [The log](unit-build.log.gz) records
`:app:testUiQaUnitTest` and **BUILD SUCCESSFUL in 54s**; full top-level Gradle
argv is not supplied and is not reconstructed.

[The original summary](unit-test-summary.json) uses 88 per-file records rather
than v2's nested suite schema. Their counts independently sum to **621/0/0/0**.
All original XML hashes are preserved. The subsequently retained
`.tmp/control-plugin-candidate-v3/unit-test-results.tar.gz` has now been
independently parsed: all **88 XML files** match their original per-file hashes
and counts, reproducing **621 tests / 88 suites / zero failures, errors or skips**.
The archive is **49,806 bytes**, SHA-256
`666919efc2547e642f8692be6e75fb81d7aa9a68bb2fe3f173a236a0fea2d8fa`.
It remains local with its 88 XML files and two Gradle binary result files;
no binary archive was copied. The retained snapshot was read, not live build
outputs, and no tests were rerun.

[verification.json](verification.json) records every XML hash and that boundary. The source scope
excludes independently changing physical harness and native work. Pending native
numeric-budget changes are not qualified by this JVM pass. The earlier
[595-test](../plugin-candidate-jvm/README.md) and
[616-test](../plugin-candidate-jvm-v2/README.md) snapshots remain intact at their
own revisions. The [QA-only v2 APK](../plugin-candidate-qa-v2/README.md) predates
this source, remains provisional and was not installed; v7's device passes used
old app `9beca481…`. No new-feature APK/device, performance, production or active
recovery acceptance is inferred.

[manifest.json](manifest.json) binds exact original and stored bytes; gzip
members are lossless. Authored README/verification are also hashed, excluding
the manifest itself. No live build outputs were read, no build or tests rerun,
and no device action or binary copy was performed for this archive.

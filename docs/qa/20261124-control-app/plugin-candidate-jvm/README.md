# Plugin candidate: 595 JVM tests pass

The retained root run reports **595 tests in 85 suites**, **zero failures,
errors or skips**, on source
**`2a4d310e455182ebf9ab577fe80d920fd20579b5`**. This is host JVM evidence for the
integrated feature work, separate from the older `9beca481…` phone candidate.
It does not qualify the new features on a device.

The later [JVM v2 run](../plugin-candidate-jvm-v2/README.md) passes 616 tests in
87 suites on `1ac4a80`; its separate source/receipts do not change this earlier
595-test snapshot.

## Exact retained receipts

- [Source inventory](unit-source.json.gz): 474 input hashes, recorded start
  **2026-11-24 16:32:48.416474 UTC**. Its scope is main/JVM sources and build
  configuration; the physical harness is explicitly outside that frozen scope.
- [Result](unit-result.json): exit **0**, `source_unchanged=true`, finished
  **2026-11-24 16:34:24.396022 UTC**.
- [Suite summary](unit-test-summary.json): all 85 per-suite counts and original
  XML hashes, including the description and plugin-contract tests.
- [Build log](unit-build.log.gz): `:app:testUiQaUnitTest` and
  **BUILD SUCCESSFUL in 1m 35s**. The supplied receipts do not retain the complete
  top-level Gradle argv; no command is reconstructed from the task log.

Archive checks independently match all **474 captured hashes** to the exact
commit and sum the 85 distinct suite records to **595/0/0/0**. Individual XML
files are not part of the supplied retained packet and were not read from live
build outputs or recopied during the concurrent app build. Their hashes remain
the original summary's assertions; the arithmetic check is not a fresh XML
parse or test execution. [verification.json](verification.json) records that
boundary explicitly.

The subsequent root app/release/Android-test/lint build from `01719e0`
[failed with exit 1](../plugin-candidate-build-attempt1/README.md); its exact
receipts are separate, with no accepted APK or new device install. Later source
changes and planned reruns are not covered by this `2a4d310` JVM pass.
Host success does not imply packaging,
Android flow, performance or active-recovery acceptance. Existing private-display
and physical results on app `9beca481…` retain their own scopes and failures.

## Integrity

[manifest.json](manifest.json) binds exact original and stored hashes/sizes.
Both gzip files decode byte-for-byte to their supplied originals. README and
verification are authored records, also hashed; the manifest excludes itself.
No APK, cache, build directory or credential is copied. This archive performed
no Gradle/compiler invocation, test rerun, phone action or source edit.

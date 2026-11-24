# Plugin candidate JVM v2: 616 tests pass

The retained root run reports **616 tests in 87 suites**, **zero failures,
errors or skips**, on source
**`1ac4a807c2f8713865abb00ea3dfb2fcac234016`**, exit **0** and unchanged source.
The [595-test run](../plugin-candidate-jvm/README.md) remains separately bound
to its earlier `2a4d310` source; it is not relabeled as this later pass.

## Exact evidence and checks

- [Source inventory](unit-source.json.gz): **476 inputs**, recorded start
  **2026-11-24 16:48:09.476941 UTC**. Scope is main/JVM sources and build
  configuration; independently changing physical harness inputs are excluded.
- [Result](unit-result.json): exit 0, `source_unchanged=true`, finished
  **16:49:13.632325 UTC**.
- [Suite summary](unit-test-summary.json): 87 distinct suites, per-suite counts
  and original XML hashes.
- [Build log](unit-build.log.gz): `:app:testUiQaUnitTest` and
  **BUILD SUCCESSFUL in 1m 3s**. The complete top-level Gradle argv is not in
  these supplied receipts and is not reconstructed.

All **476 captured hashes** independently match the exact commit. Summing the
suite records reproduces **616/0/0/0**. Compared with the older summary, new
`PhoneMcpProviderBudgetTest` contributes six tests and
`AndroidMcpPluginQueryBudgetTest` contributes 13; `AndroidMcpProtocolTest`
increases from nine to eleven. These are verified summary counts, not a claim
that the test names alone establish device coverage.

[verification.json](verification.json) records those checks. Individual XML
files are not in the supplied packet and were not read from live build outputs.
Their hashes remain original summary assertions; summary arithmetic is not a
fresh XML parse or test rerun.

## Qualification boundary

No final new-feature APK has been supplied or accepted by this bundle. The
earlier [combined app-build failure](../plugin-candidate-build-attempt1/README.md)
remains preserved. Root's later reported v7 physical runs target **old app
`9beca481…`**, not this new feature candidate; their raw receipts are being
retrieved separately. This JVM pass makes no new-feature device, performance
or active-recovery acceptance claim.

[manifest.json](manifest.json) binds the exact originals and lossless gzip
representations, plus authored README/verification; it excludes itself. No APK,
compiled binary, screenshot or credential is copied. Archive work performed no
build, compiler invocation, test rerun, live-output inspection or phone action.

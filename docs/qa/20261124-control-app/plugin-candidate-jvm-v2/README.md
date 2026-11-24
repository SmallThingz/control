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

[verification.json](verification.json) now also records independent parsing of
all **87 original XML files**, each matching its recorded suite hash and counts,
from root's retained `.tmp/control-plugin-candidate-v2/unit-test-results.tar.gz`.
XML totals reproduce **616/87/0/0/0** (tests/suites/failures/errors/skips). The
archive is **49,240 bytes**, SHA-256
`dfbe644297e79512ccb6aa000239432c127bc8eb0d4751f19caf1e4aa88b3168`;
it contains 87 XML files and two Gradle binary result files and remains local.
It was saved before later runs could overwrite outputs. No live build output was
read, binary archive copied or test rerun.

## Qualification boundary

No final new-feature APK has been supplied or accepted by this bundle. The
earlier [combined app-build failure](../plugin-candidate-build-attempt1/README.md)
remains preserved. The separately [archived v7 physical runs](../physical-floating-v7/README.md)
pass 11 non-UI tests and one bounded IME test on **old app `9beca481…`**, not this
new feature candidate. The delayed screenshot is not first-frame/Home-fit
evidence. This JVM pass makes no new-feature device, performance or active-recovery
acceptance claim.

[manifest.json](manifest.json) binds the exact originals and lossless gzip
representations, plus authored README/verification; it excludes itself. No APK,
compiled binary, screenshot or credential is copied. Archive work performed no
build, compiler invocation, test rerun, live-output inspection or phone action.

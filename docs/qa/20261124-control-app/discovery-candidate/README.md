# Discovery candidate: build and static evidence

This bundle preserves the discovery candidate's host results, artifact identities
and bounded static checks. **It contains no device pass for this candidate.** At
the coordinator's recorded checkpoint, the phone still had the older **52e** app;
signed QA **9beca481… was not installed**, and physical observer **cfd85478… had
not run**. Its fullscreen-contract conflict must be resolved before use. No phone
operation or build was performed to create this archive.

## Exact sources and results

| Component | Source and evidence |
| --- | --- |
| Main app and physical harness build | Control `0948e62a0f6edccc3f3e08d0c52c616c10986b26`; [build-source.json](build-source.json) captures 536 input hashes, including all 16 Android-test source files. All 536 independently match that commit. |
| Shared library | `b264272fba049b51ff157d997f3599c96a60fcba`, as recorded in the build source receipt. |
| JVM run | Control `a3aae84c7e535eca6b7c60206ea56aae5a4f07b9`; all 470 [unit-source.json](unit-source.json) inputs match the later build snapshot. |
| Discovery fix | Integrated as `a3aae84c7e535eca6b7c60206ea56aae5a4f07b9`, retaining isolated origin `f583ee40d6dc924ef0a0fc6096a64c562f953826`. |
| Reused private-v4 observer | Harness/build source `202e6ec268e5a092b7e00044be82fbf5bab67183`; its earlier provenance is in the [b264 archive](../b264-integrated-candidate/README.md). It is distinct from the newly built physical harness. |

The [JVM summary](unit-summary.json) records **553 tests in 82 suites**, zero
failures, errors or skips. The [unit result](unit-result.json) records exit 0,
unchanged source and completion at **2026-11-24 14:51:58 UTC**. This includes four
discovery regressions covering delayed discovery versus credential reads/drafts,
failure/retry, owner retirement/close, and coalescing/forced refresh. It does not
measure a phone speedup.

The [build result](build-result.json) records exit 0, unchanged captured source
and completion at **2026-11-24 15:03:42 UTC**. The selection includes QA, release
and physical Android-test artifacts, QA lint and release vital lint. Archived
QA lint reports **151 warnings and no errors**; this is separate from JVM counts.

## Artifacts and bounded checks

| Artifact | SHA-256 |
| --- | --- |
| Signed QA app | `9beca4817e478905cc541a1e2905eee2cf16d45b8aff810d25f121223067b499` |
| Signed physical observer | `cfd854789b80fa15eec66743cbad2187e43e0b73dacda02c15b8aa609f1ba5eb` |
| Reused private-v4 observer | `cb2aa0ed89354fbf7586daf718d7f32cba7b5c21c608ffc697d001bff896511b` |

[Artifact identities](artifact-identity.json) retain sizes and the unsigned QA,
release and physical build hashes. The [QA signer receipt](control-uiqa.apk-signer.txt)
and [physical signer receipt](control-physical-test.apk-signer.txt) record verified
v3 signatures using the same public Android Debug certificate, SHA-256
`52e99e059ac6720c9e09ff33766dca5eb90d97cead0ffa3566c60f18c7d01654`.

The passing [app audit](app-audit.json) is **preview-mode QA packaging evidence**:
package `app.smallthingz.control.uiqa.cloud`, version `0.1.0-uiqa.cloud`, code 36,
non-debuggable, shell-profileable, no bootstrap credential assets, and passing
signature/manifest/16 KiB packaging checks. It does not qualify a newly signed
production release or establish installation.

The [physical ABI receipt](candidate-physical-abi.json) and
[private-v4 ABI receipt](candidate-private-v4-abi.json) pair those exact observers
with QA 9beca481. Both pass with zero missing types, methods or fields. Each
leaves **five hidden framework methods unverified**. Their scope is DEX symbolic
presence with superclass/interface lookup, excluding access, invocation kind,
reflection and execution.

The physical ABI generator's [input inventory](physical-abi-generated/inputs.json),
[generated rules](physical-abi-generated/rules.pro),
[TraceReferences rules](physical-abi-generated/trace.pro) and
[diagnostic trace](physical-abi-generated/trace.log) retain the exact 75-type
boundary and its diagnostic limitations. The trace's accepted non-runtime
diagnostics do not establish runtime compatibility.

## Audit invocation history

The coordinator reports two rejected collector invocations before the retained
passing audit: the first left the audit's default expected version `0.1.0`, which
does not match QA's `0.1.0-uiqa.cloud`; the next requested `--relative-paths` while
the mapping was outside the report directory. These are **collector configuration
errors, not app faults**. The [audit implementation](../../../../scripts/release-audit.py)
checks the expected version and requires every relative artifact, including the
mapping, to be beside the output report.

The retained pass records the correct QA version and absolute artifact/mapping
paths. Original stderr/commands for the two rejected invocations were not present
in the candidate receipts; their sequence is coordinator-reported, not a newly
reconstructed terminal record. No failed invocation is relabeled as passing.

## Integrity and local-only outputs

[manifest.json](manifest.json) records the original source path, byte count and
SHA-256 alongside the stored count/hash for all 16 copied receipts. Copies are
**byte-for-byte**, with no output-path normalization or redaction. Only the
filename `source-before.json` becomes `build-source.json`. The manifest also
hashes this authored README; it excludes itself from its hash inventory.
Absolute paths inside receipts are historical build locations, not a promise
that files at those paths remain available or unchanged.

The [archive result](archive-result.json) records the verified compiled-model and
report archive: **241 entries, 607,766 bytes**, SHA-256
`5d43ad9a3b1e2ce6af9cf425625a8067cadfb2f680629f4f1013cf6deaebb1b0`, plus verified
mapping archives. The actual
[compiled archive](../../../../.tmp/control-discovery-candidate/compiled-models-and-reports.tar.gz)
remains **local only**; it is not included here. APKs, signature deltas, compiled
binaries, raw mappings, build logs and the unit XML archive are also omitted.
Their omission does not expand the coverage of the retained summaries.

The prospective runtime contract is **floating-only**, preserving the live
**421 dp width** and current rotation-specific height/bounds. Earlier functional
passes remain historical and do not override that contract. Candidate runtime,
keyboard-origin composition, performance, recovery and production readiness
remain unqualified; see the [active qualification document](../../../CONTROL_PRODUCTION_QUALIFICATION_20261124.md).

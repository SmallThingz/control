# Completed RD QA build: preserved before release completion

The QA build at **`67361ac238073f0810562f89a7963f65b5189846`** completed
with exit **0**. The retained log reports **BUILD SUCCESSFUL in 24m 20s**;
the actual lint XML contains **150 Warning issues, zero Error/Fatal issues**.
All **1,263** recorded source-file hashes match both the RD files at snapshot
time and the exact tracked Git blobs at that commit.

This packet preserves the completed QA stage while the separate release build
continues. The captured `results.json` contains only the completed **qa** entry;
the captured producer `provenance.json` has no final finish field. These are
immutable observations, not a later completed-release receipt. No build,
compiler, process mutation, APK signing/audit/install or phone action was
performed to create this archive.

## Build and source receipts

- [results.json](results.json) retains the exact Gradle argv, exit code and
  timestamps: **17:10:52.834042–17:35:19.171024 UTC**, 2026-11-24. Tasks include
  QA lint/model generation, physical-runner Android-test Java compilation and
  `assembleUiQa`. Android-test compilation is not device execution or a claimed
  test-APK assembly.
- [qa.log.gz](qa.log.gz) losslessly retains the **41,635-byte** log, original
  SHA-256 `91c132da0cf44213e62fc3ddb47928e4cd73698d01569305cf63293808885c3b`.
- [source-hashes.json.gz](source-hashes.json.gz) retains the **174,104-byte**
  producer source inventory, original SHA-256
  `72faefea6c10e951357653767eb4513c30c3fc732db21247b18bbd9469108794`.
  [source-verification.json](source-verification.json) records that its complete
  path set and all 1,263 SHA-256 values match the commit's Git blobs.
- [provenance.json](provenance.json) retains the exact observed toolchain,
  runtime-bundle identities, B264 library pin and empty source-differences list.
- [lint-results-uiQa.xml.gz](lint-results-uiQa.xml.gz) retains the exact
  **160,815-byte** lint XML. Counts were parsed independently, not inferred from
  the console summary.

## Local R8 evidence ready for review

Cloud directory:
`/workspace/control/.tmp/control-final-673/build-evidence`

Fresh owned RD archive:
`/mnt/downloads/dev/ai/control/.tmp/control-qa-build-evidence-67361ac-20261124.ex6l4mp9`

The cloud directory contains `mapping.txt.gz`, `configuration.txt.gz`,
`seeds.txt.gz`, `usage.txt.gz`, `resources.txt.gz`, plain lint XML, source hashes,
provenance, results, `qa.log`, snapshot and transfer/source-verification receipts.
R8 payloads remain in these local archives, with their hashes retained in Git.

| File | Original bytes | Original SHA-256 |
| --- | ---: | --- |
| `mapping.txt` | 18,377,315 | `29ca96a8c483e2e8d85185af2ab15d34a5876d80dba472145a685c200a991f41` |
| `configuration.txt` | 44,030 | `d4ec785f91f6468a45fa8a8bcf0362138dee4c17c6a33eca92f85e854bf0fb24` |
| `seeds.txt` | 172,969 | `87f5e5d322480641c0cb5170e858e98316ee1fa5feeaf2481c4e1c4ef71e2ce5` |
| `usage.txt` | 1,784,386 | `7021e30c4e4035405d3f515075d238aedda8f8f01338da0b103219075b04cf8b` |
| `resources.txt` | 55,653 | `bb54e04f6b2cb5c51d19ae92e5a713f95b1daf579f44c0ad83738b1eba77f18b` |

The mapping header records R8 **9.5.28**, min API **28**, mapping format **2.2**.
Its retained gzip is **1,538,512 bytes**, SHA-256
`28e5a299ed4478ff9b7c90f7aa9b42913b3a6eb79e47e2ff530538341fd30565`.
The configuration gzip is **8,593 bytes**, SHA-256
`d28ae5406eb89094430ffcd67afefef43aab99ce7e9387d9a3bd61cdad1733ea`.
These identify the preserved mapping/configuration; no independent symbol or
signed-APK equivalence audit is claimed by this capture.

## Snapshot and transfer integrity

[snapshot.json](snapshot.json) records capture at
**17:37:08.846517–17:37:11.145793 UTC**. All ten selected producer files were
unchanged after copying. Each original path, size and SHA-256 is bound to its
retained compressed or identical representation. Mutable producer metadata was
copied into a fresh owned directory, never overwritten in the build worktree.

[transfer-receipt.json](transfer-receipt.json) records the verified
**2,211,840-byte** transfer tar, SHA-256
`b4918f3dceaeb0b1145c0f4f66451f1450d428d111beaac8084d9fe39cf5625e`.
Five bounded base64 reads from that exact RD archive were passed directly to
local staging without model-visible payload or an exec URL/relay. All **11**
transferred file hashes and all **10** original-file hashes after decompression
were verified. Only the newly owned intermediate transfer chunks were removed.
No APK or shared cache was copied, deleted or changed.

[verification.json](verification.json) and [manifest.json](manifest.json) bind
the compact durable packet. This QA build evidence does not establish release
completion, signer correctness, installed feature behavior, active recovery or
performance; those require their separate actual receipts.

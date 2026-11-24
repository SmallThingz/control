# F1 pin-only QA candidate build

Control `fa370c215c4c441ea05ada59a601b2ed08c8e484` and NativeUI
`a0e6cc74e6a5b16e4a4717e614d08aadab02ba88` built successfully, with source
and preserved prior inputs unchanged. This is a candidate artifact receipt,
not runtime, performance, release, or deployment acceptance.

- Signed QA: `e0477f3824f6d75fea817844c328527701163b0003fe84be5ac483d495b61e53`, 34,564,441 bytes.
- Unsigned QA: `5e3aa6d321b850189a874d20cbed18d1a5ec15bc6ad12edc3002baa3597ed232`, 34,547,634 bytes.
- Certificate: `52e99e059ac6720c9e09ff33766dca5eb90d97cead0ffa3566c60f18c7d01654`.
- Build began 23:00:27 UTC and exited0 at 23:08:16 on 2026-11-24; driver, capture, packaging, signing and public audit all exited0.

Exact canonical RD paths and hashes are in [completed-handoff.json](rd/completed-handoff.json).
The run is `/mnt/downloads/dev/ai/control/.worktree/f1-icon-density-qa-rd/.tmp/qa-build-f1-icon-density-20261124`.
The signed APK is `artifacts/control-uiqa-signed.apk`; public audit records are
in `signing/`. The immutable 44-member packet is `packet-transfer.tar.gz`,
1,945,295 bytes, SHA256 `c4d5c8015ec710e3b4e0c0f4f1845641dbf02c0c03364a28d9f18a98718af5cd`.
Full source inventories, actual models, map/config, classes and runtime JAR
observations remain RD; no APK, JAR, class, or packet archive is copied here.

## Executed scope

The [exact command and terminal result](rd/packet/qa-result.json) requests
`generateUiQaLintReportModel`, `generateUiQaAndroidTestLintModel`,
`compileUiQaAndroidTestJavaWithJavac`, and `assembleUiQa`, with
`-PrcUiQaInstrumentation=true -PrcUiQaRunner=physical`. Normal Gradle
dependencies ran, including new library compilation, native bridge and app R8.
Toolchain/cache reuse did not bypass normal incremental checks.

The two model sets were regenerated for this candidate. Candidate test classes
are not the selected observer: immutable observer `9b752d1c...` remains sourced
from `adffb568...` with its own e17 provenance. No observer assembly/export,
library self-target test APK, full JVM suite, full lint suite, or release was run.
Gradle's normal assembly dependencies included lintVital; the copied old full
lint report is explicitly excluded by [lint-scope.json](rd/packet/lint-scope.json).
Historical e4 JVM 636/561 results are references only, not F1 test results.
The retained changed-library host controls report six positive passes and
four mutation rejections (6/1/6/6 failures, all compilation exits0); they were
not rerun and do not establish Android performance.

## Actual compiled and signed evidence

[The runtime class comparison](rd/packet/native-ui-compiled-delta.json) covers
2,004 classes before and after. Exactly three changed: the owner
`NativeStandardIconButtonView`, `ActionVisual`, and `ActionVisual$1`.
`controller$1` is unchanged; no class outside this family differs. Comparisons
include debug line metadata; they do not assert that only one class changed.
The new runtime JAR is 10,648,161 bytes,
SHA256 `63d50e3b9dd686571967df10c4d30556cc08b5e139832690768755d213c7ae73`.

[Public audit](signing/app-audit.json) passes the exact certificate, package,
version36, non-debuggable/non-test-only/profileable flags, arm64 and 16KiB
packaging checks. Canonical tunnel payload hashes remain unchanged.
All 123 original ZIP entries retain exact payload hashes; three V1 signature
entries were added. [R8 pairing](signing/signed-r8-pairing.json) binds both
actual DEX markers to map ID
`4259bd2159385815f757ca2bec8e10fa94cd92dac64fe6b802dc46e7150a6cd1`.
The initial optional map-ID extraction in `payload-pairing.json` searched an
underscore spelling and returned an empty list; that original record remains
unchanged, with the separately corrected hyphenated R8 JSON pairing retained.

Signing used the existing cloud key without exporting private material.
Large cloud signing files were kept in RAM-backed `.tmp`; exact signed bytes
and public receipts were uploaded to RD and independently rehashed there.
RAM-origin paths in raw audit records are preserved; the handoff binds them
to the canonical RD artifact without relabeling the original audit.

## Remaining qualification

Heisenberg owns fresh two-app original-symbol/ABI proof for this target with
the unchanged 9b observer and baseline eae. Prior f233 acceptance cannot be
reused. No proof, device update, Android regression, improved frame timing,
paired campaign, or release readiness is claimed by this archive. Root alone
owns device work. Earlier daemon, signing-wrapper and diagnostic failures
belong to their original attempts and remain preserved.

Manifest and validation records cover these compact public copies only;
the original full packet and producer receipts retain their own hashes.

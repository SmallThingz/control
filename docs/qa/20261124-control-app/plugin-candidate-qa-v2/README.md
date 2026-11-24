# QA-only v2 build: passed, provisional candidate

Root's source **`1ac4a807c2f8713865abb00ea3dfb2fcac234016`** builds QA, the physical
test observer and QA lint successfully in **5m 18s**, exit **0**, unchanged
source. **No final candidate acceptance or new app installation is claimed.**
Root plans to supersede this build with the post-call-unknown and numeric-budget
P2 fixes. This selection is QA-only; it is not a successful production release
build or a replacement for the preserved failed combined build.

[Source](source-before.json.gz) records 545 inputs, all independently matched to
the exact commit, starting **16:54:41.597516 UTC** on 2026-11-24. All 476 inputs
from the [616-test snapshot](../plugin-candidate-jvm-v2/README.md) match this
build snapshot. [Result](build-result.json) records completion at
**17:00:00.527433 UTC**. [The log](build.log.gz) records `lintUiQa` success and
**151 warnings**; root reports zero errors. No XML/SARIF lint report was
independently archived for this packet.

[Artifact identity](artifact-identity.json) records signed QA
**`bd4aea6f84c0489c247a40a68051582fb92f2a5747acdef266be011c7ed63979`**,
**34,560,345 bytes**, and signed observer
**`2176278ef6f70b31a291cde4fc09e2c5439da5aae2b904548be32d6772307796`**,
**832,289 bytes**. Both retained signed APKs were independently rehashed;
recorded raw build-APK hashes were not rechecked against live build outputs.
[QA signer receipt](control-uiqa.apk-signer.txt) and
[observer signer receipt](control-physical-test.apk-signer.txt) record the same
verified v3 certificate `52e99e059ac6720c9e09ff33766dca5eb90d97cead0ffa3566c60f18c7d01654`.
Archive work checked these receipts but did not rerun signing or signature tools.

[common-v7-abi.json](common-v7-abi.json) pairs this **new QA APK** with the v7
observer and reports zero missing types/methods/fields; **five hidden framework
methods remain unverified**. Its symbolic DEX scope excludes access, invocation
kind, reflection and execution. This is distinct from the
[actual v7 device runs](../physical-floating-v7/README.md), which used **old app
`9beca481…`**. No execution of `bd4aea6f…` is inferred from those passes.

[verification.json](verification.json) binds the retained local APK paths and
checks. No APK or mapping is copied; files remain under
`.tmp/control-plugin-candidate-v2`. [manifest.json](manifest.json) preserves exact
source/stored hashes and lossless gzip receipts, plus authored records, excluding
itself. The later [621-test JVM snapshot](../plugin-candidate-jvm-v3/README.md)
belongs to newer post-call-fix source `a758641`; it does not rebuild or qualify
this older APK. Performance, production and active-recovery acceptance remain
open. No build/compiler invocation, phone action or binary copy occurred here.

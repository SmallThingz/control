# Owner integration and retention repair: 52e6d4f

Published library `52e6d4fdc005059dac4863620cdfbfb84e75d1a6` merges qualified
a39 with owner main `1de3e27`, then repairs the unrestricted caller-child ink
boundary in `ReverbRetentionSection`. The immutable source passes **561 JVM
tests in 93 suites** and **74 actual CM component tests** below. These results
qualify shared components; full application and performance acceptance remain separate.

Final tracked-harness APK: SHA-256
`4ab1921694a5610b83eb7fc0ac2b1e72daf187bb19789f5fc7f77f319d3ad02a`,
15,941,206 bytes, package/target `smallthingz.ui.cloudqa`, device UID10712.
Its identity receipt binds the exact library and all six harness input hashes.
The earlier assembly accidentally selected the historical temporary harness;
that APK was excluded from installation. The corrected tracked-harness rebuild
passed in 50 seconds, produced a different hash, and was independently verified
after installation. The obsolete harness source was archived and retired.

| Selection | Tests passed | Display |
| --- | ---: | --- |
| Main/settings and retention caller ink | 5 | 265 |
| Browser chrome | 9 | 266 |
| Credential/selector wrappers | 19 | 267 |
| Detached application widgets | 2 | None |
| Permission/help/transfer information | 4 | 268 |
| Command transcript | 9 | 269 |
| Browser panels | 5 | 270 |
| Rich app choices | 8 | 271 |
| Sensitive modals | 10 | 272 |
| Permission focus | 3 | 273 |

The new attached retention regression passes: changing ancestor page paint
refreshes arbitrary caller ink above an unchanged opaque group, and a later
local group-paint change also refreshes it. The browser suite includes the a39
throwing-retirement and reentrant-admission regressions. Reverb owner message
`22239` independently confirms the retention contract defect, accepts its narrow
production repair, and says the a39 fixes address both browser counterexamples.

Every phase sequence is complete and every invocation reports owned-display
release. The wrapper process receipt briefly failed; the same operation was
reconciled and drained, never replayed. Its post-snapshot was delayed. Primary
endpoint metadata changed during screen/wrapper and detached-widget observations;
transcript also has two new tracker entries. Other selected intervals have no
new parsed history events. These observations do not establish causation or
complete keyboard isolation: the reducer remains `not_established` throughout.
Concurrent headless work was announced on the shared phone; test durations are
functional evidence, not performance benchmarks.

Final package uninstall reported `Success`; removal of its APK and ten owned
baseline files exited successfully. The follow-up package-path marker was
malformed, so it is not independent absence evidence. All test Activities and
displays already had their own successful cleanup receipts. The device claim
was released and Reverb received the terminal gap in message `22245`.

Complete streams, phase validation, before/after reductions, JVM results,
build logs, source identities and cleanup are in
[the compressed receipt manifest](evidence-52e/manifest.json). The final APK
remains in `.tmp/qa-52e-evidence/qa-52e.apk`; generated Gradle outputs were cleaned.

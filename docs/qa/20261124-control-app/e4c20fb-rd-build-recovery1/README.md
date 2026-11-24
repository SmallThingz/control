# e4 QA-only recovery 1: passed, captured; runtime gates open

The unchanged app **`e4c20fbc9f47c9e24ac130fb42bb85cf97798ed9`** / library
**`e17bec64e38a2d4f1758f993dc1199a57b321a1a`** passes the separate QA-only recovery.
The [original QA failure](../e4c20fb-rd-build-attempt1/README.md) remains failed,
preserved and **cause unclassified**. The original **636 app / 561 library JVM
tests are retained, not rerun**. No physical/performance acceptance follows.

| Evidence | Actual result and scope |
| --- | --- |
| [QA result](qa-result.json), [complete compressed log](logs/qa.log.gz) | Exit **0**, finished **20:19:41.165883 UTC**; Gradle reports **BUILD SUCCESSFUL in 7m 35s**, **117 tasks: 5 executed, 112 up-to-date** |
| Command scope | The same five requested QA tasks: lintUiQa, both QA/AndroidTest lint models, AndroidTest Java compilation, assembleUiQa; no JVM test task in this recovery command |
| [Driver terminal](terminal.json) | Exit **0**, finished **20:19:50.646292 UTC**, session **281474976710657**; its `BUILDS_COMPLETE_CAPTURE_PENDING` is the earlier checkpoint, resolved by the later capture/handoff |
| [Retained JVM receipt](retained-jvm-results.json) | Original exit **0**, **19:54:06.722233 UTC**: app **636 tests / 90 suites**, library **561 / 93**, zero failures/errors/skips; `jvm_rerun:false` |
| [Exact lint XML, compressed](lint-results-uiQa.xml.gz) | Independently parsed **150 warnings / zero errors**; original **160,965 bytes**, SHA-256 **`fb0e2c14bf4dab78ac575a3b871c7c08284ca38c2ba789dae2d09d98746e2a2d`** |
| [Capture receipt](qa-ready.json), [capture stdout](capture-driver.log), [completed handoff](completed-handoff.json) | QA-ready capture **20:20:15.491648 UTC**; capture/archive exit **0**, no blockers; source unchanged, **1,646 app / 924 library** inventory entries reported |
| Unsigned QA APK | **`682d85334e5d0caf58b237028896f1fbd805cd67915c1761f5d2e9097a038341`**, **34,547,602 bytes**; same bytes as the preserved failed-attempt output, now bound to this successful command/capture |
| [Failure reference](original-failure-reference.json) | Failed attempt exit **1** and its independently retained APK remain unqualified in that historical receipt. Matching APK bytes do not turn that failed command into a pass |

The [new provenance](provenance.json) and capture receipts bind source inventory
SHA-256 **`b3f6d47212e9adb8b6800fac11b518a4c5d894408ad6e9a033a7dce2ee7394a4`**
before/after, source pin **`c3592ad2…`**, and selected common-v8 observer
**`bf76b282748ace5f28b88cd596ad5b751209fe932db77121308736d45a6561cb`**.
Mapping and configuration bindings are respectively
**`6be2636c87b73e5800149e7306b302444cf905db5df6db0e2ac88b6aa6ebcb7b`** and
**`47c4215a4bb6baa3e0964926f23a95b15db0d13a351a833d593a267ed3cf97ef`**.
These payload/inventory hashes are RD producer bindings, not another source,
JAR, mapping or APK hash sweep by this archivist. No new library self-target
build/run occurred; the earlier e17 ART result keeps its library-only scope.

The [RD packet receipt](packet-transfer-receipt.json) records **231 members**,
**2,056,809 bytes**, archive SHA-256
**`53ed4f71796aced8deda05cdf04354043ef17e85b8086730a551eafb3e8b0441`**,
snapshot **`5627261c99cda771e8bc0f653a6f4e1a1be8fab6c8493ac69fc4aaa36a51e6d5`**.
Its `actual_transfer_performed:false` describes that full archive's capture
checkpoint. This documentation instead contains **eleven selected public
receipts/logs, 32,546 source bytes**, retrieved read-only through DC with each
hash/size checked locally, plus the supplied handoff and exact lint XML/receipt.
See [public transfer receipt](public-receipts-transfer.json). The full archive
was not fetched, nor its 231 members independently replayed here.

[Verification](verification.json) passes **26/26** new checks. [Manifest](manifest.json)
binds originals and lossless gzip outputs; no APK, JAR, mapping payload, secret,
screenshot or phone content is included. No build, runtime test, signer, install
or release was run by this archivist; RD reads accessed only named evidence files.
The capture checkpoint
records an unsigned APK, no device actions and no production acceptance.
Signing/install/release outcomes need separate receipts; owned physical flow,
IME, performance and active recovery remain open in the
[qualification handoff](../../../CONTROL_PRODUCTION_QUALIFICATION_20261124.md).

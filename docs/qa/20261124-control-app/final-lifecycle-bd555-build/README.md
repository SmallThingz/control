# Combined lifecycle candidate: build and signing

Control `bd555487b3c746c65006b606fe1dab2ac7197977`, directly on F1
`fa370c215c4c441ea05ada59a601b2ed08c8e484`, retains NativeUI
`a0e6cc74e6a5b16e4a4717e614d08aadab02ba88` and its 925-file pin.
The nine changed files exactly integrate Newton bdbdd8c/ebb54eb/f8020d9,
Darwin db2dcee and Planck 264344f. Native/build inputs are unchanged.

R is `/mnt/downloads/dev/ai/control/.worktree/final-lifecycle-qa-rd`.
QA evidence is `R/.tmp/qa-build-final-lifecycle-20261125`; release evidence is
`R/.tmp/release-build-final-lifecycle-20261125`. Both builds and both signing
and audit flows completed with exit 0. All source inventories match before
and after; old inputs and the immutable QA packet survived release checks.
No device actions, deployment or runtime/performance acceptance are claimed.

| Artifact | Bytes | SHA256 |
| --- | ---: | --- |
| Unsigned QA | 34550150 | `1ce793bbc7769904d1b35ef4e95a9ffcbc71ae8b88530bbebfc67b205d071aef` |
| Signed QA, 52e | 34568537 | `903efdfcfa1a6ef4c01ab0a161da31dfe3c228f211e714021a72945a17bfe51f` |
| Unsigned release | 34474188 | `c818f72fbddc17e59bdd0166f9684d188a8e2652932319b9f5f0fa27e66340aa` |
| Signed release, 7ec | 34494635 | `fc44e597c9e4c600211bf52f769fb01912ceb5db6823b2b236428db5042fff10` |

Canonical signed paths are QA evidence `artifacts/control-uiqa-signed.apk`
and release evidence `artifacts/control-arm64-v8a.apk`. Private signing
material was neither printed nor transferred. Public certificates are
`52e99e059ac6720c9e09ff33766dca5eb90d97cead0ffa3566c60f18c7d01654`
and `7ec1120aabe42899d857c04fe90e24d4586cf3c4201b8a05b5dbcfb4ce49ffea`.
Both payload pairings, R8 map-ID associations, signer verification and 16 KiB
alignment checks passed. The production audit requires a non-profileable
release and the current Control payload/ABI checks.

The new focused combined JVM run passed **143 tests**, zero failures/errors/
skips, including all three changed test classes and their MCP/session/recovery
neighbors. This is a new candidate run, not the historical F1 JVM reference.
QA explicitly ran lintUiQa, both app/AndroidTest model generators,
compileUiQaAndroidTestJavaWithJavac and assembleUiQa with instrumentation
opt-in and the physical runner. Release ran lintRelease and assembleRelease
without instrumentation properties. Normal dependency checks remained enabled.
Each variant reports 150 warnings and zero errors/fatals; normalized ID,
severity, message and app-relative location signatures exactly match e4,
ignoring line shifts. This comparison is not a new source-level review of
every historical warning.

QA packet `packet-transfer.tar.gz` is 1991214 bytes,
SHA256 `459064d0f8d3a8f06875e3cb72af92741f9f1bb22cec55fbba83f5b84e69f1ef`,
with 56 round-trip-verified members. It preserves full source inventories,
raw/compressed mapping and compiled app configuration, fresh app and test
models/classes, actual resolved JAR observations and the new target identity.
The selected observer 06f/3d8c remains separate from candidate-source test
classes. Heisenberg owns separate fresh target proofs for installed 9b and
replacement 06; no old F1 proof or observer acceptance is reused here.

Start with the exact [QA handoff](receipts/qa/completed-handoff.json),
[release source receipt](receipts/release/signed-release-source-receipt.json),
[release production audit](receipts/release/artifacts/control-arm64-v8a-current-audit.json),
[JVM summary](receipts/qa/jvm-summary.json), and
[archive validation](archive-validation.json).
[Original paths and hashes](receipts/original-path-manifest.json) bind all
60 retained public records to RD. Full APKs, JARs, mappings, compiled classes,
source inventories and logs remain in their exact RD namespaces; this archive
contains no duplicate binary payload tree. Original source-review limitations
and historical failures remain preserved in their original lanes.

Cloud signing used an owned RAM-backed `.tmp`; only the verified signed APK
and public receipts returned to RD. No additional tests, builds or signing
were performed to package this archive. The initial sparse-path git-add
rejection was resolved with scoped `--sparse`; it did not affect build inputs.
Six whitespace findings in the exact captured scripts and tool output are
retained and listed in archive-validation.json; their bytes were not normalized.

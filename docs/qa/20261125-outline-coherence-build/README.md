# Coherent owned-outline candidate build

Exact Control `c73aef34ddfb4e1be5cac5e36cd4a0a62b79460f`, tree `34def7102c154c034babd4f377571409532ea1d7`, direct parent `7530138778fd37429fe5d9f00834b32426edfd2e`, pins NativeUI `40b5aaf710af213eee30a5b2da619ee18d1e5da7`. Only `third_party/native-ui/source.json` changes. Its 929 entries contain 927 unchanged inputs, one changed production source and one added mounted Android test. The pin SHA256 is `f212c9de5d90d76d31211f801a3ff242070d7d1c4b69781831b030f86ae38d2f`. No unrelated bind proposal is included; the defective93 candidate was not built alone.

Both source branches were published and independently read back before dispatch. Root's exact40 source clearance binds Planck's 105-check review, SHA256 `d67e4bcbedd172701bd92313789f91d27d34042c6252d63da0d6ec1733775279`. The source freeze, publication receipts, bundle bindings and producer adaptations are retained here.

The [completed handoff](qa/completed-handoff.json), SHA256 `d3801c752051c4dcae2088437d432542d8d2f9070aeb11196950c503080fc2b4`, binds the actual sources, commands, maps, models, runtime JARs, APKs and public signing audits. The earlier [QA-only handoff](qa/qa-signing-handoff.json), SHA256 `82e5eac9f3522ade8565d51c7aa68f1ccdef3cb6d29a5727fb4dce9915d9f043`, remains unchanged.

| Artifact | SHA256 | Bytes | Public signer |
| --- | --- | ---: | --- |
| Signed QA | `3cb65a6924f157a7dd09143d97bb2d705aaa21df77b7693bb1f62aaee640fd78` | 34552153 | 52e99e...1654 |
| Signed release | `b017b9705178773c84b35d78cd462169199999538a3df36173256418429095c6` | 34478251 | 7ec112...ffea |
| QA mapping | `c7cd1d4147ea6460a72ea941b27c80050e6689241e918a70798a514e37de830b` | 18458061 | n/a |
| QA mapping gzip | `519d987500a6958199a59bbb935715c62a8fde86ba00e0ccd3246ac9c39bd864` | 1500175 | n/a |

## Actual results

- **57 app JVM tests passed**, zero failures/errors/skips. The test task executed; Gradle completed in 2m33s.
- Explicit app AndroidTest Java compilation, both requested lint models, QA lint, minification, assembly and tunnel-payload verification passed. The current app test inventory contains42 classes and is not a rebuilt selected observer. QA completed in7m22s,117 tasks.
- Release lint/assembly completed in5m53s. Existing7ec signing/current-production audit passed. QA52e signing/current audit,16KiB alignment, unsigned/signed payload pairing and map/DEX pairing passed. Both packages are arm64-v8a, versionCode36. QA is profileable; release is not.
- QA and release each retain exactly150 warning signatures, identical to753 after the recorded path/line normalization. No new signature was introduced.
- The actual NativeUI runtime JAR changes2004 to2005 classes. All five changed/added class entries belong to `NativeMaterialButtonView`, including `OutlineGeometry`; no class outside the changed production-source family differs. The receipt enumerates observed bytes.
- Native APK payloads are byte-identical to753. Source-before/after, all929 library input hashes and protected prior artifacts remained unchanged.

The corrected15-case/70-assertion host receipt and selected historical-API compilation receipt were rehashed, **not rerun**. The original32-assertion/six-mutant evidence remains historical and preserved. Five mounted library Android methods are **COMPILED_NOT_RUN**. This lane built no library fixture APK and performed no device, profiler, UI, emulator, installation or deployment action. Runtime/performance and observer compatibility acceptance remain separate. The release is **UNDEPLOYED**.

## Locations and natural terminals

Let `R=/mnt/downloads/dev/ai/control/.worktree/outline-coherence-qa-rd`, `Q=R/.tmp/qa-build-outline-coherence-20261125`, and `E=R/.tmp/release-build-outline-coherence-20261125`.

- QA: `Q/artifacts/control-uiqa-signed.apk`; cloud/RAM copy `/dev/shm/control-outline-coherence-signing-20261125/.tmp/control-uiqa.apk`.
- Release: `E/artifacts/control-arm64-v8a.apk`.
- Mapping/model/JAR paths and every hash are in `Q/completed-handoff.json`. Fresh snapshot: `Q/packet/snapshot.json`, SHA256 `f688b6991c4e95e352819ab9be6f7689d8b908f13ecd4bed1caa1addc5899d5d`.
- Preparation: `/mnt/downloads/dev/ai/control/.tmp/outline-coherence-build-prep-20261125`. Exact commands and reuse details: [producer guide](pipeline-prep/REUSE.md) and [build plan](BUILD_PLAN.md).

Setup session281474976711450 ended0 at66168. Actual pipeline original66233/session281474976711455 ended0 at66853: QA, capture, packet, release, and release-sign/audit all ended0. Cloud signing99342 ended0 at49791c. Finalizer66855/session281474976711543 ended0 at66867. Build-resource release66869 reported `released=true`; archive collector66892 ended0. Exact terminal tool receipts are in [execution-terminals.json](source-prep/execution-terminals.json). No failed build or test invocation occurred in this new lane.

The QA APK was transferred once through the retained66-chunk producer transport after capture, then checked against its complete34534814-byte unsigned SHA256 `153e148ee89d5b53a45b04379efde55f865d8ee61c3bb188f22de1655ba25e07` before signing. Chunks and originals remain preserved. Native return exchange independently verified the signed APK and public metadata on RD. An earlier metadata-only native export returned an opaque resource URI; it was not used as an APK transfer or acceptance result.

The canonical compact RD archive has84 members,97222 bytes, SHA256 `b2f9608ee00e317023980c8efd3fe6771094100abffea5c4d6c157afdb3807d7`. Every archived member and decompressed original hash was verified during cloud extraction. Its [original index](archive-index.json) is byte-exact; additional source-review/adaptation/terminal evidence is separately indexed by this directory's manifest. Original producer-script and raw-diff whitespace is preserved rather than normalized.

The separate test-only floating fixture descendant407908b is outside these app artifacts. Its review and future packaging require their own source/runner binding and root go-ahead; this build remains frozen to40b5.

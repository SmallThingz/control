# sRGB channel-table candidate build

Exact Control `7530138778fd37429fe5d9f00834b32426edfd2e`, direct parent `b4d1fae436b01b18ee74a29929b34837977dbbaa`, pins NativeUI `7e4b0c382d255d4251e60c81306c35a2eeb1977d`. Only `third_party/native-ui/source.json` changes: 925 prior entries unchanged, one production source changed, two tests added (928 total). No outline or credential-deferral patch is included.

The [sealed handoff](qa/completed-handoff.json) binds the source inventories, actual commands, APKs, mapping/configuration, current models and JAR observations. Large canonical outputs remain on RD under `/mnt/downloads/dev/ai/control/.worktree/srgb-channel-qa-rd`.

| Artifact | SHA256 | Bytes | Public signer |
| --- | --- | ---: | --- |
| Signed QA | `d3e8eef41bdec5c3f07b9323b3bad8417de0d38e781acd29c575086f9deee52f` | 34552153 | 52e99e…1654 |
| Signed release | `2eeebe74032c948906c940a5a501f518e4cd6379631c5ddc236f6052640091ea` | 34478251 | 7ec112…ffea |
| Library Android fixture | `e0553260f86e55eafe368d03bed1e6e2f531a58451dc5af7e70617b69b8f985c` | 16080553 | 8f5ae8…5825 |

- **57 app JVM tests passed**, zero failures/errors/skips. Explicit app AndroidTest compilation, app/test lint-model generation, QA lint, minification, assembly and tunnel-payload verification passed. QA took 3m19s (117 tasks).
- Release lint/assembly and existing 7ec signing/current-production audit passed. QA 52e signing, unsigned→signed payload pairing, map/DEX pairing and 16 KiB checks passed. QA and release each retain the same 150 warning signatures as b4; no new warning signature appeared.
- The actual NativeUI runtime JAR has 2004 classes before/after. Only `smallthingz/ui/controls/SelectionContrastKt.class` changed. The compiled-delta receipt records observed bytes, rather than assuming source equivalence.
- The producer's retained **14 library host JVM tests** are hash-bound and were not rerun. The new library Android fixture build passed in 3m14s (48 tasks). Its three numeric methods are compiled and present in the inspected class; they were **not executed on Android by this lane**.

The fixture package and instrumentation target are `app.smallthingz.control.nativeui.tests`, runner `androidx.test.runner.AndroidJUnitRunner`, same certificate as retained fixture9572. The build-local AGP testApplicationId override leaves the production namespace unchanged. `testOnly` is absent and the fixture is debuggable. Filter exactly `smallthingz.ui.controls.SrgbLuminanceAndroidTest` methods:

1. `everyRuntimeTableEntryMatchesTheOriginalChannelBits`
2. `fullArgbLuminanceMatchesOriginalBitsAcrossRepresentativeColors`
3. `alphaIsIgnoredForEveryPrefixAcrossRepresentativeRgb`

## Preserved outcomes and limits

The original driver session `281474976710666` ended1 **after the fixture Gradle build and public signature verification succeeded**: the metadata parser expected a numbered signer, while this tool emitted `V2 Signer:`. [Original failure](library-test/failure.log) and [terminal](library-test/terminal.json) remain unchanged. [Metadata-only reconciliation](library-test/audit-reconciled-terminal.json) completed0 in session `281474976710657`, checked the exact single expected signer and finished class/manifest/source checks. No fixture build or signing rerun occurred. Release continuation `281474976710659` then completed0; final handoff metadata session `281474976710696` completed0.

The initial local bundle-ref preparation failure and transport-only failures are retained under `prep/` and `transport/`. A missing ephemeral transfer callback failed before any chunk read; an oversized cloud exec argument failed before process creation. Both were reconciled without build/test replay. Five whitespace notices in exact producer scripts/raw aapt output are retained in `format-check.json`; those historical bytes were not normalized. The original compact RD archive has 95 members, 100094 bytes, SHA256 `7dc0fd4c66745203033240caab0f856f0ffe107e8db155eb61327f367cd94cae`; its [original index](archive-index.json) remains byte-exact. Additional small transport/collector metadata are listed in this archive's manifest.

All previous canonical artifacts and source inventories remain preserved. No device operation, installation, runtime/performance acceptance, observer compatibility acceptance or deployment is claimed. The build-resource claim was released after terminal completion.

## Immediate consumer paths

- Cloud/RAM QA: `/dev/shm/control-srgb-channel-signing-pascal-v1/.tmp/control-uiqa.apk`
- Cloud/RAM fixture: `/dev/shm/control-srgb-channel-library-transfer-pascal-v1/.tmp/control-nativeui-tests.apk`
- Public small handoff: `/workspace/control/.tmp/srgb-channel-build-public/completed-handoff.json`, SHA256 `feec95a7798df9b21b41cb607db32777a6fec2a292077f3fe703d5c37fcb891c`
- Same handoff on RD: `R/.tmp/qa-build-srgb-channel-20261125/completed-handoff.json`
- QA capture: `R/.tmp/qa-build-srgb-channel-20261125/packet-transfer.tar.gz`, SHA256 `afce432cad71f0a44cacbf1cf40953d26520443b3689d4778a682e50f17193b0` (1987647 bytes).

Full filenames and raw/compressed hashes are in the handoff; naming and historical failures are preserved. Both source branches were independently verified published: `codex/srgb-channel-table-candidate-20261125` and `codex/srgb-channel-table-20261125`.

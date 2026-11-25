# Combined Settings status candidate

Source **e99027b893339fa7bf0bca0d1e8f4221b2294be9** is a direct child of
462b65bd6051c9054e83221171ecb40f87e6358c. Its exact23-path delta matches reviewed
7c85e46b213ee270ae5d147e799c457ada7f0b2d: PhoneActivity status-reset wiring,
PhoneSettingsDraft status policy, seven new tests and20 retained evidence paths.
It fixes stale draft feedback after Undo following denied Apply. Library
**a0e6cc74e6a5b16e4a4717e614d08aadab02ba88** and925 pinned source entries are
unchanged. Root reports exact publication to `codex/settings-status-candidate-20261125`.

QA and release build, signing, payload pairing and current-app audits passed.
No installation, runtime acceptance, new observer build or compatibility proof
is claimed. Canonicalc93 APKs, bindings and receipts remain unchanged.

| Artifact | Bytes | SHA256 |
| --- | ---: | --- |
| QA unsigned |34550238|54f78eb6077a2f35c4e6abc2a4f4c900862925286e26987523a4f9215826dad5|
| QA signed52e |34568537|b13e227f40b9fca124e17b5cf75cc3f5b07f3b436c86fde669db2827186401f4|
| Release signed7ec |34494635|06c4ee6e5c297d24ac1674e8c808dfb20a5139d5737be807045ae5a99482ee17|

R is `/mnt/downloads/dev/ai/control/.worktree/settings-status-qa-rd`.
QA evidence is `R/.tmp/qa-build-settings-status-20261125`; release evidence is
`R/.tmp/release-build-settings-status-20261125`. The signed QA APK is also retained
at `/dev/shm/control-settings-status-signing-pascal-v1/.tmp/control-uiqa.apk`.
[Completed handoff](qa/completed-handoff.json), SHA256
6ca2101e562c775d96421d6fe223a358ae9c3d9938b76532949dd6dad2512d68,
contains exact RD paths and source/artifact associations; its cloud/RAM copy has
identical bytes. Planck and Averroes received the full sealed handoff directly.

## Validation

- **200 candidate JVM tests passed**, zero failures/errors/skips: previous158-test
scope rerun plus4 Settings visit,10 application-state,21 draft and7 new status
controls. Per-suite XML descriptors and scope are retained; no historical result
substitution. Producer host controls remain separately labeled source-derived
host evidence, without rerun.
- Required instrumentation opt-in/physical runner and explicit Android-test Java
compilation passed, alongside both model-generation tasks, full QA lint, minified
assembly and normal tunnel-payload verification. Candidate test classes are not
selected06 observer bytes.
- QA and release each have150 warnings, zero errors/fatals. ID/severity/message
and source-relative location signatures matchc93 exactly; line/column shifts are
excluded. No warnings were suppressed or acceptance gates changed.
- **1691 Control +925 library source hashes** are unchanged before/after. Same-run
capture records48 actual external runtime JAR observations,8 retained shared-original
matches, current NativeUI JAR bytes and four APP/MAIN model XMLs.
- Separate output trees and private cache copies preserve earlier canonical
artifacts. QA and release completed independently; the connector reused numeric
session281474976710657 after QA terminal0 for the release invocation. Exact
commands, source, directories and start/end receipts disambiguate those runs.

The immutable56-member QA packet remains RD-only:1996345 bytes,
SHA2560d4ee1cc68578f2ce719048e11eda6227c4316bab348ba4b2c3a9a7373a7ba54.
No APK/JAR/map payloads are copied into this compact public archive. Full runtime
and device behavior, including the actual Undo-after-Deny flow, remain separate
qualification work. No isolated marker performance attribution is made for this
combined candidate.

[manifest.json](manifest.json) binds42 byte-exact original RD files. The archive
index also covers this README and local preparation/publication metadata.
Original compiler-script EOF whitespace and aapt2 output whitespace are retained.

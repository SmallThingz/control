# Provider marker candidate build

Exact source **462b65bd6051c9054e83221171ecb40f87e6358c**, direct parent
bd555487b3c746c65006b606fe1dab2ac7197977, pins unchanged NativeUI
a0e6cc74e6a5b16e4a4717e614d08aadab02ba88 (925 source entries). Only
ControlImport.kt changes production behavior; the commit also contains22 evidence
paths. Root reports publication to `codex/provider-marker-candidate-20261125`.

Both QA and release build, signing, payload pairing and current-app audits passed.
No device action, new observer assembly, runtime qualification or production
acceptance is claimed. Existing903 and all protected artifacts remain unchanged.

| Artifact | Bytes | SHA256 |
| --- | ---: | --- |
| QA unsigned |34550158|35392c9334eb937569d11b9e7912a6c0dd446ab037a9c68fcc30c3f3b11ec08f|
| QA signed52e |34568537|c93c1b1cfd0ee3d9125b5f4ea7b2f6dbe96705ef286f8419eab13bd15f46ab22|
| Release signed7ec |34494635|126d2c467ba70e5fb23d4b45ef7c94f673e826f28b4ceea1958c675ba08877d4|

R is `/mnt/downloads/dev/ai/control/.worktree/provider-marker-qa-rd`.
QA artifacts and the immutable56-member packet are under
`R/.tmp/qa-build-provider-marker-20261125`; release artifacts are under
`R/.tmp/release-build-provider-marker-20261125`. Actual absolute paths, mapping,
compiled configuration, R8 IDs, models, JAR observations and hashes are in
[completed-handoff.json](qa/completed-handoff.json). No APK/JAR/map payloads are
copied into this public archive. The original packet is1991399 bytes,
SHA256ca3ea4e01450f5d560187a04bfc61d0bf469aab507d965f2efcef8e6585386d6.

## Validation and preservation

- 158 actual candidate JVM tests passed, zero failures/errors/skips:
143 lifecycle/recovery tests plus15 ControlSettingsImportTest cases. See
[jvm-scope-clarification.json](qa/jvm-scope-clarification.json) and the retained
per-suite XML descriptors in [jvm-summary.json](qa/jvm-summary.json). Historical
143-test results were not substituted. Planck's19 focused source-derived host
controls are retained without rerun and remain host-only evidence.
- QA explicitly compiled Android-test Java with instrumentation opt-in and the
physical runner; generated both model sets; ran full lint and minified assembly,
including the normal tunnel payload gate. Candidate test classes are not the
selected immutable06 observer.
- QA and release each have150 warnings, no errors/fatals. Normalized signatures
match the completedbd555 reports exactly; line shifts are excluded. No warning
was suppressed or removed.
- 1670 Control and925 library source hashes are unchanged before/after. Actual
runtime inventory contains48 external JAR rows and8 retained shared-original
matches. New NativeUI runtime bytes are retained on RD. Build outputs and Gradle
cache were independently copied; original trees/caches were not edited.

Build session281474976710657, capture682, and release/sign706 are terminal0
(full IDs are in retained receipts). The temporary resource claim wrapper's
incorrect response-field assertion is retained and reconciled; no build ran in
that failed probe. Both cloud publication failures and terminal RD push128 are
retained; root subsequently published the exact source independently.

The pre462/903 short trace suggests pre-frame main-thread CPU work on Settings
navigation; it does not attribute that cost to this marker change. This build
adds no device execution or performance claim. Fresh exact-target runtime and
symbol bindings remain separate from prior903 acceptance.

[manifest.json](manifest.json) preserves original RD paths and exact hashes for
44 producer files. Additional publication records and this README are indexed
by `archive-index.json`; original receipts are not rewritten.

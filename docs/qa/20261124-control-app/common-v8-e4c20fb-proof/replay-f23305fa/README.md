# Exact e4 common-v8 offline artifact proof

**Accepted offline symbol/declaration identity** for signed QA
`f23305fa1652303d7d1855ffece459188a9dafc9c168459f54f138badf023c4e`
(34,564,441 bytes), app source `e4c20fbc9f47c9e24ac130fb42bb85cf97798ed9`,
library `e17bec64e38a2d4f1758f993dc1199a57b321a1a`.
The baseline remains `eae025ec…`, observer remains common-v8 `bf76b282…`.
This is a newly executed replay bound to the actual e4 recovery capture.
Accepted `090` and `439` receipts remain unchanged.

Canonical exact receipts:

* `/workspace/control/.tmp/control-final-e4/original-symbol-review-v8.json` —
  SHA-256 `9237d51f4e7c1baceca9a4d18556bac18bd717d91066f48d6efee269db938b81`.
* `/workspace/control/.tmp/control-final-e4/original-symbol-review-v8-binder.json` —
  SHA-256 `9c83102aed341c347d9b85b62700c02859ae87d5a23794a79c4f2895dba46541`.

Exact copies are retained under `attempt/final-v8/`; `result.json` indexes all
stage results, source adaptations, raw metadata and their original paths/hashes.
The owned execution namespace is
`/workspace/control/.worktree/plugin-discovery-docs-v1/.tmp/common-v8-e4c20fb-proof`.

## Actual inputs and recovery association

The unsigned APK is 34,547,602 bytes, SHA-256
`682d85334e5d0caf58b237028896f1fbd805cd67915c1761f5d2e9097a038341`.
Independent ZIP hashing finds all 123 unsigned entries unchanged, plus three
V1 signature entries. Root's signer/audit receipts bind the `52e99e…`
certificate; this sidecar rehashed those receipts without rerunning signing.

Pascal's exact recovery archive is 2,056,809 bytes, SHA-256
`53ed4f71796aced8deda05cdf04354043ef17e85b8086730a551eafb3e8b0441`.
All 231 relative regular members and their raw manifest hashes were verified;
raw names and bytes remain under `.tmp/control-final-e4/build-evidence`.
The snapshot is `5627261c99cda771e8bc0f653a6f4e1a1be8fab6c8493ac69fc4aaa36a51e6d5`;
the manifest is `aec7ec76988365d0120f62453cf53bb3b5f82828e67401d2d43d7769b739c69d`.
The actual run directory is
`/mnt/downloads/dev/ai/control/.worktree/e4c20fb-final-rd/.tmp/qa-build-e4c20fb-20261124-recovery1`.

The normalizer independently matched all **1,646 app** and **924 library**
inventory entries against frozen Git blobs and checked equal before/after
inventories, successful recovery QA/terminal/log association, R8 mapping/config,
resolved models and runtime hash observations. Raw signing-pending labels remain
unchanged; a separate derived adapter joins root's actual signing receipt.

The original e4 QA daemon-stage failure remains failed and unclassified. Its
unsigned APK happens to match the later successfully captured bytes; that does
not retroactively qualify the failed stage. The recovery is a separate result.
Captured prior JVM evidence and 183 XML suites verify **636 app / 561 library**
tests, zero errors/failures/skips. These were retained from the earlier same-source
JVM stage, not rerun during recovery or by this sidecar. No new library ART or
self-target build is claimed.

The new model contains 48 external runtime JAR hash observations. All **eight**
shared original JAR identities were independently matched against retained local
bytes. The actual new NativeUI runtime capture also hashes to retained
`16d04846…`, 10,648,083 bytes; the raw capture explicitly references the immutable
107 payload. The sidecar rehashed that payload against the new capture instead
of downloading or copying it. No APK/JAR/raw-archive duplicate tree was created.

## Executed proof and preserved outcomes

Both pairings contain **67 member references: 52 methods and 15 fields**.
Each has 45 explicit typed inverses and 22 separately proven omitted entries
(7 methods, 15 fields), with zero other gaps, ambiguity or inverse collisions.
Both APK/DEX linkage checks report zero missing types/methods/fields.

The base stage exits **2** for the original baseline compiled-configuration gap.
The typed stage exits **2** for the 22 omitted mapping entries per pairing.
Their original receipts remain intact; the separate combined-structure proof
passes, and the final identity assembler and actual binder predicate exit **0**.
No unknown Retrace fallback is accepted as identity evidence.

Eight base and seven dependency controls passed. The initial combined unit
invocation then failed to import `typed.test_typed_review`: its sibling
`typed_review` was not on that invocation's module search path. The original
exit-1 receipt/log is retained. Running the unchanged typed test file directly
passed its eight controls; the 15 already-passing controls were not repeated.
There are **23 passing unit controls across those invocations**, with the import
failure explicitly preserved. The typed API controls pass **7 positive + 5
negative** cases. The actual binder predicate passes its positive case and
rejects all **four** negative mutations. The full campaign binder is not invoked.

Only the small `TypedRetrace.java` proof reader was compiled. No app, Gradle or
native build occurred here. RD access was limited to owned build-directory names,
named recovery metadata and four exact archive chunks; no process/cache inspection
or mutation occurred. No CM access occurred. Only the four newly generated base64
transport chunks were removed, after archive/member hash verification. All 29
historical lock files and both accepted `090` canonical receipts rehash unchanged.

`packaging-correction.json` preserves the initial package index and its empty
self-stdout snapshot, then binds the completed packaging log. It changes no
proof result and reruns no action.

## Limits

The original baseline compiled R8 configuration remains unavailable. Five hidden
SDK methods remain unverified. This proof does not establish invocation/access
kind, reflection, constant behavior, device execution, physical UI, active recovery
or performance. `final_campaign_acceptance=false` and `production_readiness=false`.

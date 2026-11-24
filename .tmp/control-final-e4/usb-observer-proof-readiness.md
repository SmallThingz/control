# USB observer proof readiness — no new artifact yet

Read-only investigation, 2026-11-24. No proof stage, test, compilation, build,
transfer or device action was run. The USB observer source freeze, APK, signer,
mapping and actual geometry are pending; no acceptance is claimed.

The apps remain exactly:

- Candidate `f23305fa1652303d7d1855ffece459188a9dafc9c168459f54f138badf023c4e`,
  `.tmp/control-final-e4/control-uiqa.apk`, source e4 / library e17.
- Baseline `eae025ec3b49f729c2c379504bb19eb20378b7980a0bb61c8dba72f796894c79`,
  `.tmp/control-perf-baseline/v1/control-uiqa.apk`.

Existing accepted proof is `.tmp/control-final-e4/original-symbol-review-v8.json`
(`9237d51f4e7c1baceca9a4d18556bac18bd717d91066f48d6efee269db938b81`). Its observer
is `bf76b282748ace5f28b88cd596ad5b751209fe932db77121308736d45a6561cb`, built from
`3c81366aded68f7e79932c47a6b25445f1391db1` / b264 with original app-artifact label
439. It was subsequently proved against f233/eae; it was not built from e17.
Retain that provenance and all existing accepted receipts unchanged.

## Minimal dependency boundary

| Node | USB observer impact |
| --- | --- |
| Observer geometry source | `app/src/androidTest/java/dev/aicore/app/phone/qa/ControlPhysicalRunner.java`, particularly `FloatingReference`, currently admits only CM width 1220, density 464 and three height/rotation tuples. A geometry-only proposal belongs here and in its focused `ControlPhysicalFloatingContractTest.java` fixture. Review the actual diff before declaring its scope. |
| Metrics/workload | Keep collector and workload bytes unchanged; do not alter collection, loss accounting, timing, navigation or classification to accommodate another display. Geometry success does not qualify metrics or performance. |
| Observer build inventory | New exact source revision, before/after inventory, compiled classes, resolved models, APK/mapping/configuration, build and signer records. All compiled test classes enter export generation, including classes not selected for a particular run. |
| Export/reference inventory | Fresh `qa_shared_abi.generate` inputs/rules from the new compiled classes and actual resolved models. A geometry-only edit may retain the same references, but source intent cannot prove that. |
| APK/DEX linkage and original members | Both f233/new-observer and eae/new-observer need fresh results. Derive the actual external types and full-descriptor member set; 56 types and 67 members (52 methods/15 fields) describe bf76, not an allowlist. |
| Typed Retrace / combined omission proof | App mappings and original JARs stay fixed, but member queries originate in the new observer and receipts bind the new base review. The audited pipeline requires fresh bound typed/combined review; merely changing the observer hash in old receipts is invalid. |
| App provenance and dependencies | Reuse the accepted e4 capture, mapping/configuration, source evidence, signing/payload evidence and `final-dependencies.json`; reuse baseline evidence and retained original JARs by hash. No app rebuild, new app packet or duplicate JAR download is needed for unchanged inputs. |
| Final identity receipt | New namespace, observer identity, accepted receipt and binder adapter. No overwrite of the bf76/f233 proof or any 090/439 proof. |

Historical collector source SHA-256 is
`1a48573b8f0c51318f9b4f3cceeb53e382780e9c160e81525811232322cc851e`
for `ControlPerfMetrics.java`; workload `ControlPhysicalPerfTest.java` is
`f2b48d1f107b6523aabfaad9096222c96394e732fe09141245fce9803837179a`.
The frozen 3c81366-to-e4 Git diff contains no changes under `app/src/androidTest`
or either QA ProGuard rules file.

The existing export inventory binds all **13 `ControlPerfMetrics*.class` files**,
including inner classes. Compare the new complete set and each class hash with
that inventory as well as source bytes. Report source/classfile equality at its
actual scope: it does not establish identical final DEX bytes after another R8
run, nor identical timing on another device. Any metrics difference needs explicit
review; never silently label it geometry-only.

## Exact retained code and inputs

All paths below are relative to `/workspace/control` unless absolute.

`H = .worktree/plugin-discovery-docs-v1/.tmp/common-v7-symbol-review`

`E = .worktree/plugin-discovery-docs-v1/.tmp/common-v8-e4c20fb-proof`

`A = E/attempt-f23305fa1652303d7d1855ffece459188a9dafc9c168459f54f138badf023c4e`

- `H/prepare_final_v8.py`: audited fresh observer export generation; currently
  hard-bound to historical bf76/3c81366/439. Derive new identity/path bindings in
  a separate owned namespace; do not run it unchanged or modify it in place.
- `H/v8-export/generated/inputs.json`: original 42-class inventory, the 13 metrics
  class hashes, four resolved model hashes, 48 target JARs and eight test-only
  source JARs. `rules.pro` SHA is
  `10e2abe6308fb4dc2cf7c2e9420e8cf44a06c779ed31620517313a68ea7515ee`.
- `A/bindings.json`: retained baseline/candidate artifact groups. Replace only the
  observer group with actual new evidence, plus honest label/provenance metadata.
- `A/review.py`, `A/typed/typed_review.py`, `A/typed/omission_structure.py`:
  audited base, typed inverse and omitted-entry proof.
- `A/final-dependencies.json`: actual e4 dependency adapter. No recollection or
  rerun of `prepare_final_dependencies.py` is needed when its inputs are unchanged.
- `A/typed/final-v8/controls/validation.json` and
  `A/typed/writer-control/validation.json`: retain existing controls with their
  original input hashes; reuse only for matching reader/compiler inputs.
- `A/assemble_acceptance.py`, `A/make_binder_adapter.py`, `A/candidate_inputs.py`:
  currently bind bf76. A new observer needs explicit identity/output adaptations,
  leaving f233/eae and all predicates/limits intact.

## Minimum replay after actual collection

1. Receive the signed observer, exact size/hash and signer/manifest/runner record;
   source freeze plus actual before/after inventories and terminal build result;
   paired R8 mapping/configuration; compiled classfiles and both resolved lint
   models. Record the actual build target/app mapping association, preserving raw
   names and source labels. No guessed hash or relabeled historical source receipt.
   Archive members must be safe relative regular files. If model paths need local
   adaptation, preserve the raw packet and record the hash-matched path adapter.
2. Check the actual source/classfile delta, including unchanged collector/workload
   and original dependencies. Use existing bytes for every matching JAR. The
   generator needs its complete resolved source/target set, not just the eight
   shared JARs later selected by the identity proof. Missing/different required
   inputs are concrete review findings, not reasons to download a duplicate tree.
3. Run the adapted fresh export once. Require its generated keep surface to equal
   the retained app keep surface under the existing strict comparison. A changed
   surface blocks this narrow reuse path; do not rebuild apps or relax the gate.
4. Run `review.py --bindings <new-bindings> --output <new-base-output>` once.
   It already performs both APK/DEX linkage checks: do not also rerun the separate
   e4 APK/DEX preparation or signing/payload audit. Verify the new observer mapping
   marker and compare actual reference/member inventories with bf76.
5. Run `typed/typed_review.py --base-review <new-review> --bindings <new-bindings>
   --output <new-typed-output>`, followed by `typed/omission_structure.py
   --typed-review <new-typed-output>/typed-review.json.gz --output <new-combined>`.
   Existing code performs two typed Retrace queries, one per unchanged app mapping.
   It unconditionally recompiles the tiny mapping reader; avoiding that compilation
   would require a separately reviewed reuse adapter, which is not prepared here.
   No app/observer rebuild is part of this offline replay.
6. Reuse unchanged unit/API/writer-control evidence, without rerunning those suites.
   Preserve original absolute input bindings; if the assembler needs its expected
   `controls/validation.json` location, copy only that small receipt and disclose
   reuse. Verify matching source/compiler/compiled-reader identities before reuse.
   Assemble a new accepted identity receipt using the retained dependency adapter,
   then validate the binder adapter against the actual new observer identity.

The base's original-baseline compiled-configuration gap and typed omitted-entry
exit-2 outcomes remain explicit; only the separate combined proof can establish
its existing narrow identity scope. Preserve unknown outcomes without automatic
retry. No elapsed-compute timeout is proposed. The old 23 unit passes, 12 typed
API controls and writer controls are not a reason to rerun unchanged checks now.

## Cost and separate device-profile nodes

Observed historical bf76 packet files total **1,350,599 bytes**; its APK is
**832,289 bytes** and compiled-model archive **145,168 bytes**, expanding to
**407,867 bytes** (42 classes plus eight model XMLs). Existing typed output totals
**176,041 bytes**, export metadata **45,312 bytes**, and the two compiled reader
classes **10,487 bytes**. These are sizing references, not promised USB sizes.
A comparable packet/replay should need only a few MiB when retained large inputs
are referenced in place. Available cloud space at inspection was **45,965,312
bytes**. There is no measured USB runtime estimate. TraceReferences requests a
1 GiB Java heap; this is a memory setting, not an elapsed-time cap.

Do not copy the two roughly 34 MB app APKs, the 10.65 MB NativeUI runtime JAR,
Gradle caches, or existing raw app packets. No deletion is proposed.

An offline ABI pass will not make the CM capture interface USB-compatible.
Under `docs/qa/20261124-control-app/performance/campaign2-binding/`,
`bind.py` pins the v8 runner source and `run_interface.py:floating_tuple` fixes
the CM tuples/density; also,
`scripts/qa/ControlFloatingLaunch.java` fixes CM dimensions. Their eventual USB
profile/fixture/transition bindings require actual USB geometry and separate root
coordination. Keep their current CM behavior and metrics protocol unchanged.
No interface/helper edits, device capture or performance acceptance are part of
this readiness review.

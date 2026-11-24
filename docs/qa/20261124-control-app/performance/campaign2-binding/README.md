# Campaign2 prospective artifact binding

Extend `.tmp/control-performance-replacement-01/campaign-prepared.json` and its
`planned-invocations.json`; preserve those files, `declaration.json`, and
`predecessor-observed.json` byte-for-byte. This is an artifact/observer supplement
to that preparation, not another campaign design. Campaign1 remains failed,
including its unmatched candidate diagnostic. No old cycles enter campaign2.

Use **`binding-input-v8.template.json`** for the prospective current-rotation
transition described in [V8_TRANSITION.md](V8_TRANSITION.md). It records the actual
v8 APK/build/source-inventory/signer and both ABI receipts hash-bound to root's
retained files. Final candidate provenance/original-symbol review and the verified
device helper path remain pending. Keep
`binding-input.template.json` and all v7 bindings as archived v7 material; that
template continues to admit only @0/@3, never @1.

Baseline remains app `eae025ec3b49f729c2c379504bb19eb20378b7980a0bb61c8dba72f796894c79`,
source `058abc651e8f94963518fcfb81737105f26b9cac`, library
`2ad480784da8e6a7724d1081d09b28a095fd9783`. The archived signed common-v7 is
`2176278ef6f70b31a291cde4fc09e2c5439da5aae2b904548be32d6772307796`, separately
built from observer source `7bab758f27b391598d775cc8bee8c25c12b58bca`.
Both new arms use common-v8 APK SHA-256
`bf76b282748ace5f28b88cd596ad5b751209fe932db77121308736d45a6561cb`, built from
root revision `3c81366aded68f7e79932c47a6b25445f1391db1`. The reviewed observer source
commit and compiled file hashes are separate from that actual build identity.
Candidate production inputs remain frozen at
`67361ac238073f0810562f89a7963f65b5189846`, as recorded in the
[source-freeze receipt](../../../../CONTROL_PRODUCTION_QUALIFICATION_20261124.md#current-integration).
The final signed app is `43960d5946cdb8fbf075b6f62ca3d0ebb3fa34d2e2a61f1dce95595416243628`;
final provenance/original-symbol review bindings remain **pending**. Its library is
`b264272fba049b51ff157d997f3599c96a60fcba`. Later documentation/operator commits
do not replace that frozen app source. Source `1ac4a80` / app `bd4aea…` was
superseded; do not bind that artifact or infer final APK identity from the freeze.

The existing 12 slot IDs, raw paths and order are retained: active **AB, BA, AB,
BA, AB**, followed by a separate full-mode **AB** pair. Each active case has
exactly 100 completed cycles per arm; full mode adds **600,000 ms idle per arm**.
Use the bound [CPU amendment](../ACTIVE_CPU_INTERPRETATION.md): CPU-ms per 100
completed cycles is `100 * CPU_ms / completed_cycles`; its paired ratios equal
the approved per-cycle ratios. For each case separately, the >=95% upper bound
must be <=1.10 (at five independent pairs: maximum ratio, coverage 31/32).
Keep durations and CPU rates descriptive for fixed work. Timed steady/idle
matching, all [strict gates](../README.md), [format rules](../FORMAT.md), failure
retention and no-retry-selection policy remain unchanged. No new thresholds,
pooling of full-mode prefixes, noise allowance, loss waiver or subtraction.

1. **Finish artifact review offline.** Root's archived
   `.tmp/control-common-physical-floating-v7/baseline-abi.json` binds the exact
   baseline/v7 pair and reports zero missing types/methods/fields. Its SDK-hidden
   and VM-metadata limitations remain. It cannot substitute for baseline/v8 ABI
   evidence. The existing `candidate-abi.json` in that directory is for **9bec…**,
   not the final candidate/v8 pair. Preserve new checks for **both** app artifacts:

   ```sh
   qa_root=/workspace/control
   qa_docs="$qa_root/docs/qa/20261124-control-app/performance"
   : "${qa_common:?set the frozen signed common-v8 APK path}"
   : "${qa_candidate:?set the unchanged final signed candidate APK path}"
   qa_baseline="$qa_root/.tmp/control-perf-baseline/v1/control-uiqa.apk"
   qa_stage="$qa_root/.tmp/control-performance-replacement-01/final-v8-artifact-review"
   mkdir -p "$qa_stage"
   for qa_role in baseline candidate; do
     if test "$qa_role" = baseline; then qa_app="$qa_baseline"; else qa_app="$qa_candidate"; fi
     test ! -e "$qa_stage/$qa_role-common-v8-abi.json" &&
     python3 -B "$qa_root/scripts/qa_shared_abi.py" check \
       --app-apk "$qa_app" --test-apk "$qa_common" \
       --android-jar /workspace/android-toolchain/sdk/platforms/android-37.0/android.jar \
       --output "$qa_stage/$qa_role-common-v8-abi.json"
   done
   ```

   Require exit 0, exact app/test hashes, `passed:true`, and all three missing
   arrays empty. Run and retain the **two-app original-symbol/mapping/jar review**
   in [COMMON_OBSERVER.md](../COMMON_OBSERVER.md) against this same v8 APK and both
   final app artifacts. Inspect both exact compiled ABI keeps/configurations;
   linkage alone does not prove original identities, invocation/access, resources
   or runtime behavior. Keep source inventory, native payload, signer, audit and
   build receipts for each app; the baseline's old provenance receipt is reused
   only for its original app, not as v8 compatibility evidence.

2. **Fill and bind the prospective inputs.** Copy the template to a new owned
   file, preserving the checked-in template. Fill the candidate's pending
   bindings/source revision, the common original-symbol review, and fresh
   observed geometry plus its evidence. Artifact paths are relative to `qa_root`
   with SHA-256 of the exact retained bytes. Do not infer geometry from a previous
   app or change orientation to manufacture a match. Recheck the predecessor's
   final two-attempt archive before start; hash mismatch holds binding for review.

   `bind.py` needs these exact artifact and existing floating launch-reference values;
   measurement gates and the original campaign plan are unchanged:

   | Input field | Required retained value |
   | --- | --- |
   | `candidate.app` | `{path,sha256}` for the final signed QA APK below `qa_root`; use its actual full SHA-256. |
   | `candidate.source_revision` | Full frozen app revision `67361ac238073f0810562f89a7963f65b5189846`, supported by the final build's input inventory. Keep `candidate.library_revision` at `b264272fba049b51ff157d997f3599c96a60fcba`. |
   | `candidate.provenance` | `{path,sha256}` for the retained source/build/native-payload/signer/audit provenance. The binder hashes this file; root must review its identity claims and referenced evidence. |
   | `candidate.abi_check` | `{path,sha256}` for JSON with `app_sha256` equal to the final candidate, `test_sha256` equal to common-v8, `passed:true`, and empty `missing_types`, `missing_methods`, `missing_fields` arrays. `baseline.abi_check` also needs the new v8 test hash. |
   | `original_symbol_review` | `{path,sha256}` for the two-app review JSON: exact `test_sha256`, `baseline_sha256`, `candidate_sha256` and `mapping_identity_and_original_member_signatures:true`. Retain both original mappings, compiled keep configurations and ABI input/jar receipts supporting it. |
   | `intended_geometry`, `geometry_evidence` | The reviewed geometry string and `{path,sha256}` for its actual evidence. Manual observed Home fit can qualify geometry; no first-frame capture is required. Fixture-window qualification alone does not prove the final Control candidate's fit. |
   | `floating_launch.reference` | `{path,sha256}` for root's existing v7-style fixture JSON. It binds `content_width_px`, `content_height_px`, `density_dpi`, `rotation`, `display_id`, logical `launch_rect:[L,T,R,B]`, and `helper_sha256`, plus retained visual/reference provenance. |
   | `floating_launch.helper`, `floating_launch.device_helper_path` | Host `{path,sha256}` for the qualified helper JAR and its exact absolute staged device path. The reference's helper hash must match. The template pins the existing v2 JAR; no helper build or transfer occurs here. |
   | `floating_window_contract`, `observer_transition` | The v8 template binds `external-floating-fresh-v3`, the hashed prospective transition declaration and complete prior-v7 identity. Keep these fields intact; archived artifacts must still verify. |

   Keep the existing prepared campaign, baseline, predecessor archive,
   strict-document and collector/workload/contract bindings. Archive common-v7
   observer/source/build/signer records; bind common-v8's new records separately.
   The final candidate build's test APK does not replace the common observer.
   All artifact descriptors use contained, non-symlink paths and exact hashes.
   The template's candidate status is prospective, not evidence that the final
   build or its identity checks have completed. The reference selects one existing
   tuple: 1220x1952/464dpi/rotation 0, or 1220x1830/464dpi/rotation 1 or 3,
   display 0. Rotation 1 requires the v8 source/inventory and distinct reference
   version; the binder refuses using the archived v7 APK as v8.
   Root supplies the current approved origin; the binder never derives it from
   an old screenshot, scaled coordinates, or a previous task. Additional reference
   provenance fields are retained. No first-frame proof field is required.

   ```sh
   qa_inputs="$qa_stage/binding-input.json"
   test ! -e "$qa_inputs" && cp "$qa_docs/campaign2-binding/binding-input-v8.template.json" "$qa_inputs"
   # Root fills the null facts in qa_inputs from actual retained evidence.
   python3 -B "$qa_docs/campaign2-binding/bind.py" \
     --evidence-root "$qa_root" --inputs "$qa_inputs" \
     --output .tmp/control-performance-replacement-01/binding-common-v8-next-01
   ```

   The binder verifies referenced bytes, observer/source inventory, both exact
   ABI pairings, original-symbol review and original selections. It copies only
   small source/gate snapshots, not APKs. It writes `binding.json`, both arm binding
   receipts, `planned-invocations-v8.json`, `campaign-bound.json`, input snapshot,
   twelve `run-NN.json` interfaces, a hash-bound copy of `run_interface.py`,
   and `files.json`, exclusively into a new directory. Each slot receives a fresh
   `secrets.token_hex(16)` nonce; duplicates fail before any output. Existing output or a
   planned raw transcript causes refusal. Partial output is retained on I/O error.
   The output is **bound_pending_root_start_review**, with no attempted captures.

3. **Root registers start, then alone operates the phone.** Complete a new
   `start-review.json` from `start-review.template.json`, referencing the binding,
   completed failure-archive/material-change review and fresh uninterrupted
   capture-window admission. Root records the actual review/authorization and
   time. Root observed an active-recording preflight at approximately 17:00 UTC
   and reported the recording ended at 17:01, with portrait fixture Window
   qualification complete. Establish a fresh recording guard and capture window
   before any launch. Preserve the completed review,
   hash it into a copy of `campaign-bound.json` as `start_review:{path,sha256}`,
   and exclusive-create `campaign-at-start.json` before the first attempt.
   Keep the original preparation and bound manifest untouched.

   For each slot, inspect its bound run interface; this performs no phone action:

   ```sh
   qa_binding="$qa_root/.tmp/control-performance-replacement-01/binding-common-v8-next-01"
   qa_sequence=0  # advance only in the preregistered order; never skip failed slots
   python3 -B - "$qa_binding/planned-invocations-v8.json" "$qa_sequence" <<'PY'
   import json, sys
   item = json.load(open(sys.argv[1]))['invocations'][int(sys.argv[2])]
   print(item['planned_attempt_id'])
   print(item['raw_transcript_path'])
   print(json.dumps(item['root_wrapper_run'], indent=2))
   PY
   ```

   v8 retains the exact existing selection `control-physical-perf-v2`, with
   `controlqa_geometry` and the runner's `controlqa_floating` JSON; its receipts
   are workload-v3. Each run interface has the complete fresh instrumentation,
   helper probe and helper launch argv, its own nonce/reference, sanitized child
   environment and expected complete armed status. Root
   verifies the installed app/observer hash, signer, package, process birth,
   admission and environment for **each** arm. Do not rebuild/rebind between
   arms, replace the baseline native payload, add filters or adjust counts.

   The plan marks each slot `requires_root_wrapper:true` and supplies a hashed
   `root_wrapper_run` file instead of a misleading standalone shell command.
   Root stages/verifies that file and the plan's `root_wrapper_adapter` through
   its existing transfer path. Import the bound `run_interface.py` into the
   existing device wrapper and call:

   ```python
   # Root device wrapper only. These values come from its existing reviewed
   # staging and preflight; this example does not install or launch anything here.
   import json
   from run_interface import run_slot, sha
   assert sha(staged_run_json) == planned_slot['root_wrapper_run']['sha256']
   run = json.loads(staged_run_json.read_text())
   receipt = run_slot(run, owned_device_attempt_parent, guard=existing_root_guard,
                      dispatch_freshness=existing_root_dispatch_freshness)
   ```

   The existing guard accepts the interface, checks admission/recording/foreground/
   IME, installed identities and selected reference, and returns its nonempty
   evidence object or raises on failure. Root keeps its existing before/after
   snapshots, task ownership reconciliation and visual qualification outside this
   adapter. No new capture barrier is introduced. The output parent must already
   exist; the slot directory is exclusive-create and never resumed or reused.

   The required `dispatch_freshness(preflight)` callback uses only the saved
   guard evidence and clocks and raises if admission has expired. It performs
   no I/O or renewed admission. It runs after helper probe/receipt and stdout
   setup, immediately before instrumentation dispatch. The concrete
   [root wrapper](ROOT_WRAPPER.md) supplies this check. Existing bindings retain
   their original adapter bytes; root must create a new prospective binding for
   the updated adapter, never overwrite binding01 or its plan/digests.

   `run_slot` requires UID 0, invokes the guard, verifies the staged JAR hash and
   runs the existing non-launch probe **before** instrumentation. It strips
   `LD_LIBRARY_PATH`/`LD_PRELOAD` and binds `CLASSPATH` to that JAR. It dispatches
   the one helper launch only after a complete `INSTRUMENTATION_STATUS_CODE: 0`
   bundle matches the exact arm/observer/source/mode/selection/contract/geometry
   and floating reference including nonce. It consumes the dispatch before
   invoking the helper, so errors or ambiguous transport cannot cause a retry.
   The armed path adds no probe or guard delay to the existing 15-second creation
   rendezvous. There is no watchdog, kill, resize, fallback, task cleanup or input.

   Preserve `run-interface.json`, `preflight.json`, `probe.json`, `launch.json`
   when available, `stdout.txt` and `orchestration.json`, including failed/partial
   files. Write failures stop dispatch but continue draining and waiting;
   unrecoverable stream failures retain consumed state and report unknown terminal
   status when necessary, requiring root reconciliation. Orchestration is not
   JUnit/workload success. Root transfers the exact transcript to the original
   slot's `raw_transcript_path`, verifying the receipt's bytes/hash. Never submit
   the instrumentation argv separately from this [existing floating workflow](../FLOATING_RUNNER.md).

4. **Retain every attempted receipt and immutable manifest version.** Before
   submission, append the slot ID/actual sequence/mode/pair/role, actual submission
   time, `transcript:null`, `retrieval:null`, and known failures to a new cumulative
   `campaign-before-NN.json`. Unattempted slots stay in the plan, not `attempts`.
   Preserve full instrumentation stdout at the bound raw path, even on failure;
   a truncated tool display or CM JSON wrapper is not the transcript. After root
   verifies the transferred length/hash, run the existing retriever:

   ```sh
   # qa_raw is the slot's retained full plain-text transcript under qa_root.
   python3 -B "$qa_docs/retrieve.py" "$qa_raw" \
     "$qa_root/.tmp/control-performance-replacement-01/extracted"
   ```

   Preserve the returned directory, `retrieval.json`, raw exports, gzip files,
   images and `.part` files regardless of exit status. In a new
   `campaign-after-NN.json`, bind the transcript and retrieval bytes with the
   [existing attempt format](../RECORDED_ANALYSIS.md#inputs-and-identity-binding),
   retaining JUnit/runner/recorder/cleanup failures and unavailable artifacts as
   null. Do not replace a failed attempt with a successful retry. A failed campaign
   requires whole-archive review before any separately declared replacement.

5. **Keep reporting limits explicit.** Save reports as new files with their
   input-manifest hashes and command exit codes. Root commit
   `2dce88a9f346f7c8647cc4d91df7c2b51cfcbbb9` integrates strict workload-v3
   support in `analyze_recordings.py`, preserving workload-v2 compatibility.
   The full offline Python suite passed **118 tests**; Aquinas independently
   accepted source review. These checks establish parser/arithmetic behavior,
   not physical performance. Use the actual workload version without relabeling.
   All strict completion, recorder/JUnit/cleanup, frame-loss and preregistered
   CPU gates remain; the separate optional metric-eligibility amendment is not
   bound here and cannot erase strict failures or grant whole-app acceptance.
   Campaign2 remains unrun in this scaffold. Final artifact identity, capture
   evidence and broader qualification remain outstanding. The retained template
   field `strict_v3_reporting_limitation_acknowledged` refers to those remaining
   qualification limits, not unavailable v3 parser support. New bindings report
   both supported workload versions and retain qualification insufficiency.
   Preserve any already written binding bytes. No presentation/first-frame proof
   is supplied.
   The actual v7 IME pass on **9bec…** is separate functional evidence: its delayed
   `before_visible` snapshot already showed IME, so it is not first-frame evidence
   and does not qualify the new candidate.

Local checks (synthetic files only, under the worktree's owned `.tmp`):

```sh
python3 -B -m unittest discover -s docs/qa/20261124-control-app/performance/campaign2-binding -p 'test_bind.py' -v
```

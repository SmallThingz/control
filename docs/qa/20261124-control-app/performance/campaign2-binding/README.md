# Campaign2 prospective artifact binding

Extend `.tmp/control-performance-replacement-01/campaign-prepared.json` and its
`planned-invocations.json`; preserve those files, `declaration.json`, and
`predecessor-observed.json` byte-for-byte. This is an artifact/observer supplement
to that preparation, not another campaign design. Campaign1 remains failed,
including its unmatched candidate diagnostic. No old cycles enter campaign2.

`binding-input.template.json` freezes the existing references and leaves missing
facts null. Baseline remains app `eae025ec3b49f729c2c379504bb19eb20378b7980a0bb61c8dba72f796894c79`,
source `058abc651e8f94963518fcfb81737105f26b9cac`, library
`2ad480784da8e6a7724d1081d09b28a095fd9783`. Both arms must use signed common-v7
`2176278ef6f70b31a291cde4fc09e2c5439da5aae2b904548be32d6772307796`, separately
built from observer source `7bab758f27b391598d775cc8bee8c25c12b58bca`.
Candidate production inputs remain frozen at
`67361ac238073f0810562f89a7963f65b5189846`, as recorded in the
[source-freeze receipt](../../../../CONTROL_PRODUCTION_QUALIFICATION_20261124.md#current-integration).
The final signed APK/provenance/ABI bindings remain **pending**; its library is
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

1. **Finish artifact review offline.** Root's
   `.tmp/control-common-physical-floating-v7/baseline-abi.json` binds the exact
   baseline/v7 pair and reports zero missing types/methods/fields. Its SDK-hidden
   and VM-metadata limitations remain. The existing `candidate-abi.json` in that
   directory is for **9bec…**, not the final candidate. Preserve a fresh check:

   ```sh
   qa_root=/workspace/control
   qa_docs="$qa_root/docs/qa/20261124-control-app/performance"
   qa_common="$qa_root/.tmp/control-common-physical-floating-v7/control-physical-floating-test.apk"
   qa_stage="$qa_root/.tmp/control-performance-replacement-01/final-artifact-review"
   mkdir -p "$qa_stage"
   # Set qa_candidate to the final frozen signed/audited APK, never a moving build output.
   test ! -e "$qa_stage/candidate-common-v7-abi.json" &&
   python3 -B "$qa_root/scripts/qa_shared_abi.py" check \
     --app-apk "$qa_candidate" --test-apk "$qa_common" \
     --android-jar /workspace/android-toolchain/sdk/platforms/android-37.0/android.jar \
     --output "$qa_stage/candidate-common-v7-abi.json"
   ```

   Require exit 0, exact app/test hashes, `passed:true`, and all three missing
   arrays empty. Run and retain the **two-app original-symbol/mapping/jar review**
   in [COMMON_OBSERVER.md](../COMMON_OBSERVER.md) against this same v7 APK and both
   final app artifacts. Inspect both exact compiled ABI keeps/configurations;
   linkage alone does not prove original identities, invocation/access, resources
   or runtime behavior. Keep source inventory, native payload, signer, audit and
   build receipts for each app; the baseline's old provenance receipt is reused
   only for its original app, not as v7 compatibility evidence.

2. **Fill and bind the prospective inputs.** Copy the template to a new owned
   file, preserving the checked-in template. Fill the candidate's pending
   bindings/source revision, the common original-symbol review, and fresh
   observed geometry plus its evidence. Artifact paths are relative to `qa_root`
   with SHA-256 of the exact retained bytes. Do not infer geometry from a previous
   app or change orientation to manufacture a match. Recheck the predecessor's
   final two-attempt archive before start; hash mismatch holds binding for review.

   The existing `bind.py` input schema needs these exact values; no new input
   schema or measurement gate is introduced:

   | Input field | Required retained value |
   | --- | --- |
   | `candidate.app` | `{path,sha256}` for the final signed QA APK below `qa_root`; use its actual full SHA-256. |
   | `candidate.source_revision` | Full frozen app revision `67361ac238073f0810562f89a7963f65b5189846`, supported by the final build's input inventory. Keep `candidate.library_revision` at `b264272fba049b51ff157d997f3599c96a60fcba`. |
   | `candidate.provenance` | `{path,sha256}` for the retained source/build/native-payload/signer/audit provenance. The binder hashes this file; root must review its identity claims and referenced evidence. |
   | `candidate.abi_check` | `{path,sha256}` for JSON with `app_sha256` equal to the final candidate, `test_sha256` equal to common-v7, `passed:true`, and empty `missing_types`, `missing_methods`, `missing_fields` arrays. |
   | `original_symbol_review` | `{path,sha256}` for the two-app review JSON: exact `test_sha256`, `baseline_sha256`, `candidate_sha256` and `mapping_identity_and_original_member_signatures:true`. Retain both original mappings, compiled keep configurations and ABI input/jar receipts supporting it. |
   | `intended_geometry`, `geometry_evidence` | The reviewed geometry string and `{path,sha256}` for its actual evidence. Manual observed Home fit can qualify geometry; no first-frame capture is required. Fixture-window qualification alone does not prove the final Control candidate's fit. |

   Keep the existing prepared campaign, baseline, common-v7 observer/source/build/
   signer, predecessor archive, strict-document and collector/workload/contract
   bindings. The final candidate build's test APK does not replace common-v7.
   All artifact descriptors use contained, non-symlink paths and exact hashes.
   The template's `candidate_status` text is historical context, not evidence
   that the final build or its identity checks have completed.

   ```sh
   qa_inputs="$qa_stage/binding-input.json"
   test ! -e "$qa_inputs" && cp "$qa_docs/campaign2-binding/binding-input.template.json" "$qa_inputs"
   # Root fills the null facts in qa_inputs from actual retained evidence.
   python3 -B "$qa_docs/campaign2-binding/bind.py" \
     --evidence-root "$qa_root" --inputs "$qa_inputs" \
     --output .tmp/control-performance-replacement-01/binding-common-v7-next-01
   ```

   The binder verifies referenced bytes, observer/source inventory, both exact
   ABI pairings, original-symbol review and original selections. It copies only
   small source/gate snapshots, not APKs. It writes `binding.json`, both arm binding
   receipts, `planned-invocations-v7.json`, `campaign-bound.json`, input snapshot
   and `files.json`, exclusively into a new directory. Existing output or a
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

   For each slot, inspect the bound command; this performs no phone action:

   ```sh
   qa_binding="$qa_root/.tmp/control-performance-replacement-01/binding-common-v7-next-01"
   qa_sequence=0  # advance only in the preregistered order; never skip failed slots
   python3 -B - "$qa_binding/planned-invocations-v7.json" "$qa_sequence" <<'PY'
   import json, sys
   item = json.load(open(sys.argv[1]))['invocations'][int(sys.argv[2])]
   print(item['planned_attempt_id'])
   print(item['raw_transcript_path'])
   print(item['android_shell_command'])
   PY
   ```

   v7's exact existing selection is `control-physical-perf-v2` with the ninth
   string argument `controlqa_geometry`; its receipts are workload-v3. Root
   verifies the installed app/observer hash, signer, package, process birth,
   admission and environment for **each** arm. Do not rebuild/rebind between
   arms, replace the baseline native payload, add filters or adjust counts.

   **Existing binder limitation:** its generated argv does not yet include the
   runner-required `controlqa_floating` JSON. The runner also waits for root's
   existing externally launched floating task. Generated commands alone are
   therefore not ready for submission. The existing [floating runner contract](../FLOATING_RUNNER.md)
   requires `version`, a fresh per-invocation `nonce`, `reference_sha256`,
   `content_width_px`, `content_height_px`, `density_dpi`, `rotation`, and
   `display_id`; these are invocation/reference facts, not final-APK fields.
   This documentation patch does not alter the binder or that launch contract.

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
   qualification limits, not unavailable v3 parser support. `bind.py` still emits
   historical v2-only text in `binding.json.strict_report_limit`; that string is
   stale and is superseded by this integrated-adapter status. Preserve any
   already written binding bytes. No presentation/first-frame proof is supplied.
   The actual v7 IME pass on **9bec…** is separate functional evidence: its delayed
   `before_visible` snapshot already showed IME, so it is not first-frame evidence
   and does not qualify the new candidate.

Local checks (synthetic files only, under the worktree's owned `.tmp`):

```sh
python3 -B -m unittest discover -s docs/qa/20261124-control-app/performance/campaign2-binding -p 'test_bind.py' -v
```

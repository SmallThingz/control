# New frozen candidate: common-v8 artifact collection requirements

**Collection/replay preparation only; new-candidate acceptance is pending.**
Root's **final source freeze**, reported effective since **18:32**, is
Control **`10707630765ddbe92544a5a4858d6809295f4015`** with NativeUI
**`e17bec64e38a2d4f1758f993dc1199a57b321a1a`**. The Git source manifest at that
Control commit independently confirms this exact library pin. This supersedes
the earlier prospective 5c64/d3b binding. The library delta is solely the
viewport-bounds test-fixture correction; both library `src/main` and Control
`app/src/main` match the superseded binding. Root reports the production `ae8`
implementation unchanged. This is a source freeze, **not a claim that an APK or
completed build exists**; no new signed APK hash has been supplied here.

Root selected the unchanged artifacts:

- common-v8 observer: `bf76b282748ace5f28b88cd596ad5b751209fe932db77121308736d45a6561cb`;
- baseline app: `eae025ec3b49f729c2c379504bb19eb20378b7980a0bb61c8dba72f796894c79`.

The old `43960d59…` candidate proof remains historical. Do not substitute the
new source revision or APK into that accepted receipt. The retained baseline
proof covers **67 reference records: 52 methods and 15 fields**, not 67 methods;
45 had explicit typed inverses and 22 used the separately validated combined
omission proof. Counts and both exact pairings must be recomputed in the new run.

The earlier collection request was sent to Pascal
`6b05d42f-8880-83ec-a450-8c63eee810ad` through `send_input`, submission
`01a20ed3-d154-727f-afe6-4fabdb853eaa`; its prospective freeze is superseded by
the final freeze above. This is guidance for his already-authorized
RD build, not a request to start another build. Root receives the same request
through this shared sidecar; Pascal was also asked to relay it because root's
agent identifier was not supplied to this thread. The corrected final freeze
and both full requirements paths were sent directly to the same Pascal agent in
submission `01a20ed8-29d8-7769-888b-c5196ecc39ce`.

## Paths to preserve from the new RD build

Root now reports **`R = /mnt/downloads/dev/ai/control/.worktree/onboarding-final-rd`**,
with the active build packet at
`R/.tmp/qa-build-1070763-20261124`. Library/JVM/QA outputs are forthcoming;
these root-reported locations do not establish a completed build or artifact.
The eventual captured provenance must independently bind them. The old helper's hard-coded
`/mnt/downloads/dev/ai/control/.worktree/plugin-final-rd` is historical, not proof
of the new location. The suffixes below are exact. Freeze the completed build's
files before later variant/test work can overwrite them; do not collect from an
unidentified mutable `latest` directory.

| Required artifact | Exact source path / selection rule |
| --- | --- |
| Unsigned QA APK | `R/app/build/outputs/apk/uiQa/app-uiQa-unsigned.apk` |
| New signed QA APK | Root's actual signing-output path, when available; record it explicitly. No signed path or SHA is invented here. |
| Complete app mapping | `R/app/build/outputs/mapping/uiQa/mapping.txt` |
| Complete compiled **app** R8 configuration | `R/app/build/outputs/mapping/uiQa/configuration.txt` |
| Source keep file | `R/app/qa-app-proguard-rules.pro` |
| Exact NativeUI source pin | `R/third_party/native-ui/source.json` |
| Final APP/MAIN lint model | The following four files under `R/app/build/intermediates/lint_report_lint_model/uiQa/generateUiQaLintReportModel/`: `module.xml`, `uiQa.xml`, `uiQa-artifact-libraries.xml`, `uiQa-artifact-dependencies.xml` |
| Resolved runtime JAR bytes and hashes | Read the `package/@roots` names from the final dependencies XML; resolve their `jars` paths through the libraries XML. Record those exact observed absolute paths, including the new NativeUI JAR. Do not guess Gradle transform paths or hash every cache entry. |
| Source/build provenance | Same-run `source-hashes.json`, `provenance.json`, `snapshot.json`, transfer manifest, command/variant/result/log and public signing receipt, at the actual immutable evidence-packet path supplied by Pascal/root. These are capture outputs, not assumed Gradle filenames. |

For each transported file retain its source path, size and SHA-256. Mapping and
configuration may be losslessly gzip-compressed; record **both raw and compressed
hashes** plus `original_path`/`original_sha256`. Preserve the full configuration,
not just a copied keep section and not the test variant's configuration.

The new signed APK must have its own byte size/SHA, unsigned-to-signed payload
pairing, public signer verification and APK/mapping R8 marker pairing. Capture
the actual R8/toolchain version and binary hash. No private signing material is
requested. This request does not initiate signing or select an APK in advance.

The source receipt must bind `1070763…`, the full `e17bec6…` source pin, build
arguments, before/after source inventory and completed exit/result. Preserve
original failures if an attempt fails. A library test pass or source pin alone
does not establish which app APK was built.

## Actual dependency capture

Preserve an exact model/hash packet analogous to the retained
`control-final-673/build-evidence/resolved-model` packet, in a **new** immutable
candidate directory. It should contain the four XML files, a new
`final-shared-jar-proof.json` and `transfer-receipt.json`.

The capture must establish:

- Source commit and exact `R`; model paths and their before/after hashes.
  `module.xml` must identify APP and `R/app`; `uiQa.xml` must identify `uiQa`,
  shrinking=true, MAIN and `app.smallthingz.control.uiqa.cloud`.
- For every resolved runtime root: library name, resolved coordinate, XML `jars`
  attribute, actual JAR path/size/SHA, before/after stability and membership in
  the final package-root model. The eight shared JARs below need explicit
  matching-original and requested-type evidence.
- Use observed **RD bytes** to populate `actual_sha256`; expected/cloud hashes
  are comparison inputs only. Matching retained local JARs need no duplicate
  transfer. Retain exact unmatched or missing-local payloads for later transfer;
  a changed shared JAR is a blocker for the existing combined identity proof,
  not an exception to its matching-original gate.
- Bind the model/JAR capture to the same immutable source/run/mapping receipt.
  A model generated later in another checkout is not final-build provenance.

The authoritative eight-JAR request, with exact cloud paths, SHA-256 values and
type lists, is:

`/workspace/control/.worktree/plugin-discovery-docs-v1/.tmp/common-v7-symbol-review/typed/final-shared-jar-request.json`

It names tracing 1.2.0, annotation-jvm 1.10.0, concurrent-futures 1.1.0,
lifecycle-common-jvm 2.10.0, listenablefuture 1.0, kotlin-stdlib 2.4.21,
kotlinx-coroutines-core-jvm 1.9.0 and JetBrains annotations 23.0.0. Its old source
revision/worktree fields are **not** applicable to the new capture. The new
NativeUI JAR is also part of the complete runtime inventory; membership in the
eight shared originals must not be assumed for it.

## Observer artifacts and optional already-produced outputs

The unchanged bf76 observer already has its own frozen APK, mapping,
`compiled-models.tar.gz`, `configuration.txt.gz` and `source-before.json` at
`/workspace/control/.tmp/control-common-physical-floating-v8/`. Its export and
source snapshot remain evidence of that observer's original build, including
the historical `app_artifact=439…` label. Do not rewrite that label to imply it
was built against the new candidate. Verify the observer bytes and rerun both
APK pairings against the newly bound candidate and unchanged baseline.

If Pascal's authorized build already produces these files, preserve them before
overwrite, without starting an additional observer build:

- `R/app/build/intermediates/android_test_lint_model/uiQa/generateUiQaAndroidTestLintModel/`
  including `uiQa-artifact-libraries.xml` and `uiQa-artifact-dependencies.xml`;
- `R/app/build/intermediates/javac/uiQaAndroidTest/compileUiQaAndroidTestJavaWithJavac/classes/`
  with every `.class` and its hash;
- any generated `qa_shared_abi` `inputs.json`, `rules.pro`, `trace.pro`, `trace.log`
  and generation receipt, with exact app/test model and tool/source hashes.

Archives must retain `app/build/...` member names and per-file hashes. These
outputs do not replace bf76's compiled inputs. If an observer change is later
proposed, its APK, mapping/configuration, class/model archive, source snapshot
and generated export must all be separately frozen and reviewed.

For a fresh export, `qa_shared_abi.generate` reads **all** selected app runtime
target JARs, test-only source JARs, compiled observer classfiles and three SDK
JARs. Remote-only paths need a labeled local relocation adapter or exact matching
local bytes. Preserve original RD XML unmodified and record any adapter's
path/hash translation; never pass RD paths to a cloud read and silently use old
target dependencies.

## Replay constraints found in the authoritative scripts

All paths in this section are below:

`/workspace/control/.worktree/plugin-discovery-docs-v1/.tmp/common-v7-symbol-review/`

| Script | New-candidate constraint |
| --- | --- |
| `prepare_final_v8.py:16–29,39–40,94–109` | Pins bf76's historical observer inputs and old439 source label, then inherits candidate bindings from `final-v7-bindings.json`. It is not a generic new-candidate launcher. |
| `prepare_final_v7.py:8–14,24–50` | Hard-codes old673/439, map/config/source-inventory hashes and evidence paths. A new candidate needs separately bound values and output paths. |
| `prepare_final_dependencies.py:13–23,46–109` | Imports old constants and pins old XML/proof hashes and worktree. The new observed model/JAR packet must replace these bindings in a separate reviewed adapter. |
| `assemble_acceptance.py:18,40–54,95–132` | Enforces the imported exact candidate source/APK/mapping/model association and the complete typed/combined/linkage/dependency checks. `--observer-sha256` alone cannot rebind the app. |
| `make_binder_adapter.py:15–27,60–75` | Pins accepted receipt `608e2364…` and the old root copy. A new adapter must derive its four flat binder fields from a newly accepted proof, preserving its false campaign-acceptance flag. |
| `review.py:201–278` | Rehashes all bound jars, archived models/classes and source keeps; demands equal keep surfaces, matching original shared JARs and no target implementation references. Do not relax these gates for the new library. |
| `typed/typed_review.py:191–205` | Pins the R8 9.5.28 builder jar and unconditionally compiles the small `TypedRetrace.java` reader. No helper compilation or replay has been executed in this preparation task. |
| `typed/omission_structure.py:63–89` | Rechecks the retained writer-control proof, tool bindings and matching originals; an echoed Retracer fallback is not identity proof. |

The typed reader uses the pinned AGP builder jar, **not** SDK `d8.jar` (the latter
is used for TraceReferences generation). If the new mapping compiler changes,
stop and qualify the corresponding typed reader/writer controls instead of
carrying R8 9.5.28 proof across versions.

Preserve old `final-v8`, `typed/final-v8`, bindings, accepted/binder receipts and
baseline artifacts. The wrappers remove prior outputs at their named paths;
therefore never invoke them in the old result directories for a new candidate.
Use a new bounded scratch directory inside the existing owned worktree, with
all Python/Java temporary files under its `.tmp`; no new broad worktree, cache
deletion or app/native/Gradle build is part of replay preparation.

Once the new signed APK hash and required packet are available, the replay order
is: fresh candidate binding/export/dependency adapter → base original-symbol and
both linkage checks → typed inverse review and negative controls → combined
omission proof → dependency-bound acceptance → binder adapter and exact-pairing
negative controls. Existing general readers take binding/output arguments; the
historical convenience adapters above require a separately reviewed rebind.
That initial requirements-only review did not edit or run scripts. The subsequent
[prospective proof preparation](common-v8-1070763-proof/README.md) now provides
separate audited adapters and input-binding tests in the existing owned worktree,
hard-bound to 107/e17. Actual inputs remain null; no candidate replay, helper
compilation or acceptance has run. The original historical scripts and proofs
remain unchanged.

The baseline's original compiled R8 configuration remains unavailable. Keep that
historical gap explicit; the combined structural proof does not recover it.
Source/reflection/constants neutrality, access/invocation-kind, five hidden SDK
methods, signer/device admission, UI, workload, recovery and performance remain
separate gates. `final_campaign_acceptance` must remain false.

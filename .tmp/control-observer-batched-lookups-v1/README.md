# Separate batched-lookup physical observer

Frozen source **adffb568dc02518e9e5538bf7fd04a9063756d4e**, parent **dd3080a48a7a317eb1b7935ba13021ab46a8fe1a**, branch `codex/usb-batched-semantic-v1`; Codex coauthor included. Pascal received the freeze and host results directly before archive work. Old a78/dd308 evidence and failures remain immutable.

The source commit changes only `app/src/androidTest/java/dev/aicore/app/phone/qa/ControlPhysicalPerfTest.java`: 47,194 bytes, SHA256 `3d46e187977a15039999dec942a086839ec2e47f38a74f42687a6a216ffd3524`. Exact patch: `observer-batched-lookups.patch`, SHA256 `8ca0fca9fd5a5f2c06156fb9d3a97381f6f6a1e5d5f7da1ee428ddf8a5304e03`.

## Scope

Root's partial CPU profile identified repeated semantic tree walks as measured observer overhead. Home, empty Settings and selected-theme state checks now use one fresh method-local semantic snapshot. Enabled and selected checks still create their original targeted fresh nodes. Resource lookup and duplicate errors remain lazy; ID/KEY/APPLY remain eager before the Settings boolean, UNDO late, and Home/theme short-circuit order unchanged.

Mixed snapshots visit every shown/attached View; null-node parents still descend. Actual EditText plus exact hint, noneditor node-or-View clickability plus exact text/description, and per-query ambiguity remain mandatory. No labelFor, ID, action-list, nearest-ancestor, first-match, enabled or visible-rectangle fallback exists. Nodes are recycled; copied strings/View identities live only within one read-only predicate, never across actions, draws or polls.

Root separately authorized the explicit standalone `findIn` type filter: impossible View types skip node creation, while children still recurse. No generic View-clickability pruning. Existing `find`, `selected(String)` and `enabled` are otherwise unchanged. Action/reveal admission remains byte identical.

The entire prefix before `home()` and suffix from `owned()` are byte identical to dd308. App e4, library e17, runner, contract and collector are unchanged. Both JUnit methods, workload version, 100x3 actions, sleeps, draw markers, snapshots, timestamps, export, capture validation and strict gates are unchanged.

## Retained controls

Command: `python3 -B .tmp/control-observer-batched-lookups-v1/run_host_controls.py --output-name host-controls-02`.

`host-controls-02/result.json` SHA256 `91943c4ade91d46faab5fd3ea73d540e798a3d1719089d283953d79aafb1fda7` binds source, fixture, harness, generated Java and logs. Actual frozen/candidate Java bodies execute against counted host API doubles, with independent expected outcomes and resource-query order checks. No second batch algorithm acts as the oracle.

| Control | Compile | Outcome |
| --- | --- | --- |
| Exact source | 0 | **51 passed, 0 failed** |
| Remove duplicate guard | 0 | 7 expected failures |
| Remove View clickability alternative | 0 | 1 expected failure |
| Editor text instead of hint | 0 | 10 expected failures |
| Prune null-node parent | 0 | 1 expected failure |
| Repeated Home walks | 0 | 1 expected failure |
| Cross-call snapshot cache | 0 | 26 expected failures |

Positive stdout SHA256: `45d00f3ca72e513475707d8e11b40ec5f785364a1e6d6d4617c080aa069bf03b`. Coverage includes repeated labels, aliases, ambiguity, editor discrimination, false clickability, lazy errors, null/hidden/offscreen branches, between-call mutations, targeted fresh reads, recycling/errors and standalone type pruning.

Stable counted fixtures show Home **6 -> 3**, empty Settings **19 -> 7**, and theme selection **15 -> 7** node creations: one tree collection plus intentional targeted fresh reads. These are small host-fixture work counts, not device timing or projected speedup.

Original `host-controls-01` compile failures are retained. Its extractor omitted `String[] THEMES`; no controls executed. The extractor was corrected without changing candidate source. Failed compiles are not counted as successful negative controls.

## Independent review and limits

Source peer review: `/workspace/control/.tmp/control-usb-physical/observer-batch-source-peer-review.md`, SHA256 `efe4f73c293733756cf1607e9b56d8f9efa0ba24aa87adaa8ee21e699f03d7ee`.

Kant frozen host review: `/workspace/control/.tmp/control-observer-batch-query-equivalence/frozen-adff-host-review.json`, SHA256 `406652fed5bea3ce0f75ddb33c30ef4311d3f3f2ce8dc71d78bce353206f4781`. It accepts exact source/control evidence for the authorized build, without rerunning the suite.

Host doubles do not establish Android traversal, merged nodes, actual action ownership/dispatch, ABI, timing or performance. Arbitrarily reentrant/call-count-dependent accessibility providers are not universally equivalent: batching and impossible-type filtering reduce callback/error-observation counts. Fresh enabled/selected reads remain intact; no universal side-effect equivalence is claimed.

New named classes: `ControlPhysicalPerfTest$SemanticSnapshot` and `$SemanticNode`. New APK identity, actual compiled inventory and two-app proof against f233/e4/e17 and retained eae baseline are required. Replace the old 19-class unchanged assumption with this intentional PerfTest delta; actual equality of all 13 metrics classes remains a build/proof check. Preserve the five unverified hidden SDK methods and historical baseline configuration gap.

`source-commit.json` binds source/provenance. This owner performed no Android build or device action. Root alone operates the phone. Old failed performance remains failed; new observer identity and fresh recording are required.

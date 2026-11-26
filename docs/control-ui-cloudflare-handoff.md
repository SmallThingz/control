# Control UI and Android Cloudflare — current handoff

Updated 26 November 2026, through host staging **66141** and semantic-helper compile/review. The new candidate is sealed and installed; **phone installation is complete; new-candidate runtime verification remains pending**. This is not production acceptance. Root owns device work after the shared phone’s earlier active turns.

## Candidate and installed state

Build source is `76d0d7f771733a52bbcd2f5a058f7606fb26ac22`, tree `6899aecbe3c48f33e23f799525b461977ce0665f`, with published UI library `6ef55ae2dd4b34fad92ff48ea5eff8d8f712e409`. The library includes upstream `cc41736d` and the two retained Control selection/presentation fixes; all 1,129 pinned inputs were verified. Fresh precise ABI rules remain byte-identical to `b540f419…1110`.

Actual assembly **65228 → 65456** completed with exit 0: lint had zero errors and 151 warnings; unsigned-pair/native checks passed. Signing, strong signed-pair symbol/access checks and canonical RD whole-hash readback passed. Native compilation reuse remains explicit; no new native runtime result is implied.

| Artifact | Sealed candidate | Installed at this checkpoint |
| --- | --- | --- |
| App, UID 11519 | `9785f8f1…11a543`, 35,797,426 bytes; source76d0/lib6ef | `9785f8f1…11a543`, same size; source76d0/lib6ef |
| Test, UID 11522 | `0319c83d…407066`, 1,016,609 bytes | Identical0319 bytes; retain historical02c5/lib523 production/install provenance |

The authoritative [new pair seal](/workspace/.tmp/control-latest-ui-6ef55-build-20261125/evidence/pair-handoff.json) has SHA-256 `f48aa5b00b5199dc82adb7e34fe56b9f40febec54b304b6a2294c7b5fad889cc`. It contains complete artifact identities and canonical paths. Fresh ABI evidence binds the retained test bytes to the new app; it does not rewrite the test's installation history. **No test replacement is needed or included.**

The [app-only packet](/workspace/.tmp/control-latest-ui-6ef55-build-20261125/install-packet/RUN.md) passed [independent source/binding review](/workspace/.tmp/control-latest-ui-6ef55-build-20261125/evidence/INSTALL_PACKET_REVIEW.json). Root reports staging at `/mnt/downloads/control-latest-ui-6ef55-app-manual-prep-20261126-01`. Its separate check/stage/install phases preserve the original grants, ownership, inactive-service, private-journal and no-replay guards. Mandatory runtime/admission parent directories are documented. Actual fresh observation66821→66823, check66828→66831, stage66839→66842 and install66851→66857 all completed with exit 0; final status was `replacement_verified`. App/test UIDs, observer identity, production public samples, caller/focus, IME, external activities and canonical grants matched. The original claim released successfully; return31089. No launch, input, credential operation, settings reset or test replacement occurred. See [actual update receipt](/workspace/.tmp/control-latest-ui-6ef55-build-20261125/evidence/actual-app-update.json).

## Last actual Cloudflare attempt and cleanup

On the installed02c5 app, normal floating Home/Settings, disabled Apply, absent Undo and Cloudflare selection succeeded. The diagnostic sequence **65742 → 65763** then failed at the first editor query with **`TREE_CHILD`**: `issued=false`, `unknown=false`, `cleaned=true`. Post-guard passed; actual exit/socket EOF and complete raw retention were recorded. No credential write, Apply, Start, tunnel or OAuth occurred. Failed lookup does not establish whether a credential field was empty.

The fixed enum identifies child retrieval/validation, not a particular node or root cause. A null child and an exception are not distinguished by that historical diagnostic. A new source-bound helper now uses typed controls and a positive census of all three fixed Cloudflare editors plus the selected provider. It permits an unavailable child only under that closed-source form contract; missing/duplicate fields and incomplete-tree absence still hold. Ownership, two-fresh-selection, private empty-value and action checks remain. This is a helper correction, not a demonstrated production app defect.

The new helper source `08216c62`, policy `7cd5744e`, and DEX JAR `a85c5ada6db960d6df11f97d849f4b0f07ca238e2ca1cc11b88aec8f7d1870ef` (22,589 bytes) completed one javac/D8 build (`64974`, terminal `6e9b24`, exit 0) and five focused policy-control groups. Independent source review found no concrete blocker. Evidence is under `/workspace/.tmp/control-cf-normal-ui-semantic-20261126/`; its successor host binding passed independent review and was staged with all 41 payload hashes checked (`66939`). Actual helper phone staging/execution remains pending. A first archive validator omitted the separately hashed freeze member and failed before extraction; the same artifact then passed the corrected member check, with the failure retained. No APK rebuild was required and no credential operation occurred.

Owned task37910 closed successfully **65768 → 65771**, restoring caller/samples. No active job or owned window remained at that return. The expired release returned `INVALID_ARGUMENT`, not success; actual return30976 and correction30978 are retained in the [diagnostic receipt](/workspace/.tmp/control-cf-normal-ui-diagnostic-20261125/ACTUAL_DIAGNOSTIC_01.json). Earlier host-directory failures and consumed attempts remain preserved.

The separate instrumentation case previously failed `ACCESSIBILITY_BINDING_TIMEOUT` before Settings/private input/Start. Its crashed-service evidence remains unresolved. The runner already applies accessibility-preserving UiAutomation flags; `--no-restart` was rejected for concrete lifecycle/teardown hazards. Neither flag changes nor longer waits are established fixes.

## Implemented; still to verify

Implemented UI includes shared theme/grain and system-accent policy, centered colored launcher artwork, responsive browser tabs, integration artwork and bounded descriptions, Chromium-unavailable feedback, and Cloudflare connection details with masked/revealable credentials. Preserve upstream palette decisions; bounded source review is not all-screen visual acceptance.

OAuth implementation supports MCP-URL-only ChatGPT setup with advanced client fields empty, client metadata discovery, S256 PKCE, owner consent, resource binding and client-bound tokens. Legacy manual client ID remains a fallback. The retained43 native OAuth fixture tests passed historically; they are not a live connection result. Older-binary rollback is not automatic because OAuth-state migration is one-way.

Next work remains separate and explicit:

1. Root observes new-app normal floating Home/Settings fit and exact owned closure in a fresh shared-phone turn. Preserve prior seals and unknown/consumed journals.
2. Stage the reviewed semantic helper on the phone and qualify the normal-UI query path on the updated app. The old diagnostic packet remains bound to02c5 and cannot be reused for the new artifact.
3. Verify actual Android Cloudflare Start, ordinary ChatGPT OAuth/owner consent and a real connected read-only `mode {}` call, then normal Stop and owned cleanup. Keep the desktop tunnel untouched. MCP/OAuth transport and optional Android app-control readiness require separate truthful results.
4. Continue Browser, populated integrations, permission states and remaining-screen visuals. Strict artwork and prior performance-threshold failures remain open. Performance admission is separate: the offscreen Key was unobserved, and private settings must not be reset to satisfy that test.

The prior handoff is preserved verbatim in [the historical record](qa/20261126-control-ui-cloudflare-history.md), including earlier builds, holds, cleanup and receipt paths. The historical bytes were preserved exactly before this replacement. Source/build reviews do not establish additional runtime outcomes.

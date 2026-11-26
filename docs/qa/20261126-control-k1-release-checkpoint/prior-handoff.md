# Control UI and Android Cloudflare — current handoff

Updated 26 November 2026, through normal-UI attempt **68453** and owned closure **68467**. The new candidate is installed and normal Home/Settings navigation was observed; **Cloudflare setup and OAuth remain unverified**. This is not production acceptance.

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

## Latest helper staging outcome

Actual staging **68189 → 68196** stopped before helper execution: two duplicated size checks still expected the older 21,374-byte helper, although the new artifact and `JAR_BYTES` were correctly bound to 22,589 bytes. The earlier source/binding reviews missed those two literals. The original failed stage and its unknown marker remain unchanged; the transfer was not repeated.

Read-only reconciliation **68222 → 68230** verified the exact new public helper hash and size. A separate operation **68249 → 68253** checked its directory, owner, inode, size and hash before changing only that file's mode from 0666 to 0600. App/test identities, production public samples, caller/focus, IME, external activities and grants matched before and after. No helper execution, app launch, input, credential operation, Apply or Start occurred. The original claim released successfully and actual return31217 handed the phone back. See the [18 exact staging receipts and root record](/workspace/.tmp/control-cf-normal-ui-semantic-20261126/runtime-staging-01/ROOT_ACTUAL.json).

The helper remains present with verified bytes and permissions. Do not rerun the consumed stager or transfer it again. A two-line child derives both checks from `JAR_BYTES`; focused host controls reproduce the old rejection, accept the corrected size and retain wrong-size rejection. Independent review passed. The frozen old packet remains unchanged. This helper-staging correction does not qualify the three-field query, tunnel or OAuth.

## Updated-app normal UI observation

Fresh launch **68373 → 68386**, exit 0, created owned floating task37949 at 1000×782 pixels, 421dpi, rotation0/display0. Root viewed the actual Home image: the colored icon was centered, the large bottom Start action was visible, and grain was visible. This is a bounded Home observation, not an all-screen layout or performance pass.

Six public helper steps passed: Settings lookup/click, disabled Apply, absent Undo, and Cloudflare lookup/click. The first credential-field query **68453** then stopped with `NODE_SEMANTIC`, `issued=false`, `unknown=false`, `cleaned=true`, and a passing post-guard. No credential emptiness result was established. No private input, Apply, Start, tunnel or OAuth occurred. Exact owned closure **68464 → 68467** completed with exit0, and the claim released successfully; return31242. The [33 exact public receipts and root record](/workspace/.tmp/control-cf-normal-ui-semantic-20261126/runtime-normal-ui-01/ROOT_ACTUAL.json) retain the failed query and successful cleanup.

The failure enum spans several semantic getters and assertions; the precise throwing expression remains unproved. Source review identified an unnecessary positive-screen-bounds requirement on every form witness, including fields outside the current scroll viewport. A narrow helper successor removes that coupling while keeping selected-target/action geometry strict. Independent source review passed; one javac/D8 build completed with exit0 (`15905`, terminal `d4f08b`). The new helper is `83df6c76…9639a3`, 22,708 bytes. Four new admission/geometry composition controls passed; they do not execute Android's census path or prove the prior exception's cause. The [build receipt](/workspace/.tmp/control-cf-normal-ui-semantic-20261126/semantic-followup/BUILD_RECEIPT.json) and [source review](/workspace/.tmp/control-cf-normal-ui-semantic-20261126/semantic-followup/SOURCE_REVIEW.json) retain those limits.

Root will use ordinary image-bound scrolling to reveal each requested field before its once-only query, with all three positive empty checks still required before any credential entry. No consumed step or old context may be replayed. The new helper's device binding/staging and runtime checks remain pending; the installed app/test pair is unchanged.

## Implemented; still to verify

Implemented UI includes shared theme/grain and system-accent policy, centered colored launcher artwork, responsive browser tabs, integration artwork and bounded descriptions, Chromium-unavailable feedback, and Cloudflare connection details with masked/revealable credentials. Preserve upstream palette decisions; bounded source review is not all-screen visual acceptance.

OAuth implementation supports MCP-URL-only ChatGPT setup with advanced client fields empty, client metadata discovery, S256 PKCE, owner consent, resource binding and client-bound tokens. Legacy manual client ID remains a fallback. The retained43 native OAuth fixture tests passed historically; they are not a live connection result. Older-binary rollback is not automatic because OAuth-state migration is one-way.

Next work remains separate and explicit:

1. Preserve the bounded Home/Settings result and exact owned closure; continue the remaining screen/fit checks without claiming them complete.
2. Finish the narrow helper correction, then use a fresh context and ordinary scrolling to qualify all three Cloudflare fields. Preserve both failed queries and the failed staging reservation; do not replay them.
3. Verify actual Android Cloudflare Start, ordinary ChatGPT OAuth/owner consent and a real connected read-only `mode {}` call, then normal Stop and owned cleanup. Keep the desktop tunnel untouched. MCP/OAuth transport and optional Android app-control readiness require separate truthful results.
4. Continue Browser, populated integrations, permission states and remaining-screen visuals. Strict artwork and prior performance-threshold failures remain open. Performance admission is separate: the offscreen Key was unobserved, and private settings must not be reset to satisfy that test.

The prior handoff is preserved verbatim in [the historical record](qa/20261126-control-ui-cloudflare-history.md), including earlier builds, holds, cleanup and receipt paths. The historical bytes were preserved exactly before this replacement. Source/build reviews do not establish additional runtime outcomes.

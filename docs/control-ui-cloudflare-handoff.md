# Control UI and Android Cloudflare handoff

Updated 25 November 2026. This is a work-in-progress handoff, not production acceptance.

## Current implementation

`b16572896c62e7c006ad64563650692cddeadaae` is published on `codex/resume-control-ui`. It pins shared UI library `bf4a8721694f7f53bcf529aec1e54532f6f01f46`; all 1,115 pinned input files were verified against the published source. This is the fixed build snapshot; do not keep chasing upstream during qualification.

The app uses the shared theme/grain recipes, centered colored launcher artwork, responsive browser tab cards, integration icons, bounded integration descriptions (at most 500 Unicode code points, with the existing byte bound), and explicit Chromium-unavailable feedback. Source coverage does not establish that every screen has passed visual testing.

Cloudflare Settings includes connection details and masked/revealable credentials. The default ChatGPT instructions now use the MCP URL and OAuth with advanced client fields left empty. Native OAuth advertises client metadata discovery and resolves ChatGPT's fixed public metadata document. S256 PKCE, owner consent, resource binding and client-bound tokens remain enforced. The legacy manual client ID remains a fallback; it is not the automatic-flow acceptance test.

The OAuth state migration is one-way for older binaries. Preserve the prior records and receipts; do not treat installing an older binary as an automatic rollback strategy.

## Verified and pending

- **Verified:** 43 focused native OAuth tests: 17 resolver and 26 core tests, zero failures. These use controlled fixtures and are not a live ChatGPT connection test.
- **Verified checkpoint:** native OAuth source `3f90c141444ce4368226fb0220d985d83e028bc6` compiled for Android and produced a signed, audited app/test pair. That intermediate app was not installed.
- **Verified:** the combined `b1657289` library/app/test compilation, packaging and signing completed. Lint has zero errors and 151 warnings. The final signed-pair audit has zero missing symbols, duplicate classes or inaccessible parents; all 55 handoff descriptors were independently verified. Fresh precise test ABI rules are unchanged. Native inputs and the three packaged native entries match the actual `3f90c141` native compilation; this reuse is explicitly recorded.
- **Final artifacts:** app SHA-256 `ada608e47c23ed22937ecded9f1fcbc2e2703ddd0a1c41d357867c4bbb7cf8fe` (35,785,138 bytes); test `c63de98bdfc936bc812891d90f7abefa6627412fb449daf1f124489f57905494` (975,649 bytes). The test is byte-identical to the installed test package. Both canonical RD copies passed stable-stat/full-hash readback.
- **Installed:** final `b1657289` / `ada608` QA app, verified by the preserving app-only update (`45554` -> `45563`, exit 0). UID 11519 and the installed test package/UID 11522 are unchanged; caller, IME, external activities and production public comparisons passed. No launch, input or settings changes occurred in this update. Private app data was inaccessible to this shell helper and is not claimed byte-verified.
- **Observed:** final-build normal Home in the actual 1000×782 / 421 dpi floating window, with the centered colored icon, shared grain, merged permission notice and bottom Start action. Root reviewed the retained image. Owned task 37700 closed with terminal 45958 / exit 0 and caller/sample restoration; Settings was not tapped. This is bounded Home startup evidence, not every-screen or strict artwork acceptance.
- **Not run:** QA accessibility grant, Android Cloudflare Start, automatic ChatGPT OAuth, and a real connected read-only `mode {}` call. Final Settings/Browser visual qualification remains pending.

The private temporary ChatGPT plugin is configured with the MCP URL alone, version 0.2.0. It is not connected. The existing desktop Cloudflare tunnel is separate and must remain untouched. The dedicated Android test tunnel has not been started.

## Continue in this order

1. Preserve the completed combined build and earlier signed artifacts/startup failures. No rebuild or test reinstall is needed for the current sealed candidate.
2. The preserving updater has completed; do not rerun it. Host staging verified 168 payloads, four existing adapters, six manual-flow sources and five Settings-flow files. Use the final bound runtime helpers against installed `ada608`; do not substitute the uninstalled intermediate app.
3. The new app's Home first launch, floating geometry and owned close are complete. Preserve those receipts; continue from a fresh coordinated turn for normal Android Settings setup.
4. Grant QA accessibility through normal Android Settings only after positively identifying the QA service, preserving production and foreign services. Observe the resulting grant separately.
5. Run the bounded Cloudflare case with private credential transport. Use ChatGPT's ordinary OAuth flow from the MCP URL, leave advanced client fields empty, verify owner consent and an actual connected read-only tool call, then perform normal Stop and owned cleanup.
6. Continue visual qualification of Browser, populated integrations, permission/request states and the remaining screens. Report actual visibility concerns before changing the shared theme.

The browser bridge timed out while inspecting the temporary plugin page. The original read-only failures remain retained. The documented recovery used a normal reload of that exact owned page after reconciliation; its new document identity and completed debugger cleanup were verified, and the original user tab was restored. A fresh snapshot succeeded. No browser/extension restart or replay of the original action occurred.

The first final-build phone admission (`44923` -> `44928`) stopped before mutation on ZFM's foreground editor/keyboard. Its claim was released successfully. After actual peer return, the distinct fresh turn completed check, stage and install with new observations/admissions. The update's release tool returned `INVALID_ARGUMENT`, not success; the later topic inventory showed Parfit as the new owner. Root published actual return with no job or window debt and is preserving Parfit's agreed test session. Neither held nor completed installation attempts are reusable.

The first parallel CM availability collection lost its output prefix; that failure is retained. A separate corrected read-only collection persisted and verified the complete raw data. It found existing hidden QA task 8995, with no ownership admitted to this task. That task, the foreground Brave session and the user's orientation were left untouched. CM is not currently admitted for installation or UI testing.

The first final-build normal Settings attempt opened the accessibility list, but stopped before its first tap: `uiautomator dump /dev/tty` returned only a 33-byte status message, not XML. No grant occurred. Normal Back, read-only reconciliation and exact owned-recent removal completed (`46577`, exit 0), restoring the caller. That narrow capture correction passed source review and 12 focused controls. A separate V6 turn then captured actual XML successfully and positively identified the QA service. No enable was dispatched: the real Android main switch is a non-clickable checkable leaf inside clickable wrappers, which the existing controller predicate does not admit. Its normal Back and exact owned-task cleanup completed (`47034`, exit 0). The fixture-backed V7 resolver passed bounded source review and 12 focused controls, including rejection of the shortcut switch and production component. Its runtime files are staged, but enabling the service remains unrun. These are controller issues, not app permission failures.

In parallel, test-only artwork diagnostic child `65148aa1968150f1d22023e64afd340d7e8c5e43` compiled against the actual installed build's targets. Its precise ABI rules are byte-identical to `b1657289`; all 79 compiled test classes are accounted for. This permits planning a test-only successor without rebuilding the app, subject to packaging and a fresh signed-pair audit. No diagnostic APK has been assembled, installed or executed. The installed `ada608` / `c63` connection-test pair remains unchanged.

## Remaining acceptance limits

Earlier performance measurements failed their recorded latency thresholds. Strict launcher-artwork comparison also has a retained failure. Neither is waived by a successful build or a visually acceptable Home screen. Active-session handoff, all-screen visual coverage and real-page browser thumbnails are not fully qualified. Do not mark the app production-ready on the evidence above.

## Coordination and evidence

Root owns actual phone/browser actions. Build/signing, UI binding, permission flow, OAuth binding and review run independently. Workers report through files/private coordination only, with no messages injected into the user's chat.

Current machine-readable status and the user-scope matrix are under `/workspace/.tmp/control-cloudflare-combined-20261125/`. The current builder status is `/workspace/.tmp/control-cimd-bf4-build-20261125/STATUS.json`. These are local working evidence, not a claim of durable off-host archival. No credentials belong in this handoff or in public receipts.

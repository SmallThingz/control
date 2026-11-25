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
- **Installed:** the earlier `3110490e` QA app. Its Home and Settings have bounded manual visual evidence. Its latest Browser turn captured Home only, sent no Browser input and closed its owned task.
- **Not run:** final-build installation/visual qualification, QA accessibility grant, Android Cloudflare Start, automatic ChatGPT OAuth, and a real connected read-only `mode {}` call.

The private temporary ChatGPT plugin is configured with the MCP URL alone, version 0.2.0. It is not connected. The existing desktop Cloudflare tunnel is separate and must remain untouched. The dedicated Android test tunnel has not been started.

## Continue in this order

1. Preserve the completed combined build and earlier signed artifacts/startup failures. No rebuild or test reinstall is needed for the current sealed candidate.
2. Use the final bound updater and runtime helpers. The installed predecessor remains `3110490e`; do not substitute the uninstalled intermediate app. Host staging verified 168 payloads, four existing adapters and six manual-flow sources without phone actions.
3. During a fresh coordinated phone turn, update the QA app while its accessibility service is still off. Observe the new app's first launch and actual floating-window geometry, then close only the owned task.
4. Grant QA accessibility through normal Android Settings only after positively identifying the QA service, preserving production and foreign services. Observe the resulting grant separately.
5. Run the bounded Cloudflare case with private credential transport. Use ChatGPT's ordinary OAuth flow from the MCP URL, leave advanced client fields empty, verify owner consent and an actual connected read-only tool call, then perform normal Stop and owned cleanup.
6. Continue visual qualification of Browser, populated integrations, permission/request states and the remaining screens. Report actual visibility concerns before changing the shared theme.

The browser bridge timed out while inspecting the temporary plugin page. The original read-only failures remain retained. The documented recovery used a normal reload of that exact owned page after reconciliation; its new document identity and completed debugger cleanup were verified, and the original user tab was restored. A fresh snapshot succeeded. No browser/extension restart or replay of the original action occurred.

The first final-build phone admission (`44923` -> `44928`) stopped before mutation: its retained sample shows ZFM's foreground editor with the keyboard open. The phone claim was released successfully; no install, launch or input occurred. Wait for that actual turn to return before a distinct fresh admission. Do not dismiss the foreign keyboard or reuse this held attempt.

## Remaining acceptance limits

Earlier performance measurements failed their recorded latency thresholds. Strict launcher-artwork comparison also has a retained failure. Neither is waived by a successful build or a visually acceptable Home screen. Active-session handoff, all-screen visual coverage and real-page browser thumbnails are not fully qualified. Do not mark the app production-ready on the evidence above.

## Coordination and evidence

Root owns actual phone/browser actions. Build/signing, UI binding, permission flow, OAuth binding and review run independently. Workers report through files/private coordination only, with no messages injected into the user's chat.

Current machine-readable status and the user-scope matrix are under `/workspace/.tmp/control-cloudflare-combined-20261125/`. The current builder status is `/workspace/.tmp/control-cimd-bf4-build-20261125/STATUS.json`. These are local working evidence, not a claim of durable off-host archival. No credentials belong in this handoff or in public receipts.

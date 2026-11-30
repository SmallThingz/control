# Control UI and Android Cloudflare — current handoff

## Current checkpoint — 27 November 2026 (Australia/Brisbane)

The [current coordination/release checkpoint](https://github.com/SmallThingz/control/blob/104ec7f8dc2fc20f29a07e51f58d18268c2f0b54/docs/qa/20261127-coordination-release/README.md)
supersedes the older installation and connection status below. Source4473 is
pushed to sole remote `main`; its lease fix passed tests and is built/signed.
The current QA app and test are installed. A normal production update actually
ran and was rejected by Android because the selected release key differs from
the installed app's signing identity; the existing app/data/CM remain intact.
No UI lease blocks installation. Production deployment requires legitimate
signing continuity, not forced cleanup or a reset. Full UI/live OAuth/performance
acceptance remains open. The following sections retain historical evidence.

**Whole verdict: NOT ACCEPTED.** Source/build closure and bounded Home observation do not establish production or whole-UI acceptance. This checkpoint records the exact built candidate; a later documentation commit does not change its source identity.

Source `26fbff6d896cd2ed2464f6bc63ff3c16d93ddc57`, library `8a1784e2a700e6a4b8daece65cc34e9a7d884987` (1129 verified inputs). QA e583 and production e61f have distinct seals below. K1 fixes unowned repeated key-down rearming: real-controller JVM evidence is 28 parent failures/41 cases versus 41 candidate passes, not Android key replay acceptance.

## Actual QA and release status

QA replacement **71431/0** verified e583; observer0319 unchanged. Home **71446/0**, task37979, showed centered colored icon, textured dark surfaces, cyan system accent and Start. Owned close **71468/0**, releaseTRUE/31601 completed. No Settings, Apply or Start in this visit; closed context consumed.

Production Gradle succeeded, but original pipeline **70940/1** remains failed: blanket app/platform declaration overlap assertion. Corrected read-only audit **71253/0** recognized five minimal R8 stubs and checked raw/effective direct-parent graphs with zero missing/inaccessible parents. No arbitrary-duplicate waiver or production rebuild. Additive reconciliation **71716/0**, signing/audit **71809/0**, sealed e61f (35,657,843 bytes), production certificate7ec. Original terminal and audit-review miss remain retained.

Release review PASS covers public metadata/provenance/signing-record consistency; no independent APK/map streaming, signature rerun or runtime qualification. Production signed, not installed/deployed. Live production transport preserved per root.

Exact seals/reviews:

- `/workspace/.tmp/control-click-repeat-build-20261126/evidence/pair-handoff.json`
- `/workspace/.tmp/control-click-repeat-build-20261126/PAIR_BINDING_REVIEW.json`
- `/workspace/.tmp/control-click-repeat-build-20261126/release-evidence/release-reconcile-01/production-handoff.json`
- `/workspace/.tmp/control-click-repeat-build-20261126/RELEASE_BINDING_REVIEW.json`
- `/workspace/.tmp/control-click-repeat-20261126/release-parent-audit-02/REVIEW.json`
- `/workspace/.tmp/control-click-repeat-20261126/RELEASE_RECONCILE_REVIEW.json`

Original terminal: `/workspace/.tmp/control-click-repeat-build-20261126/release-evidence/release-01/terminal.json`. Corrected report: `/workspace/.tmp/control-click-repeat-20261126/release-parent-audit-02/actual/actual-release-parent-audit.json`.

## User requirements awaiting acceptance

- **Theme/grain:** source uses shared theme/foreground grain and system accent, including API31+ launcher overrides. Preserve shared palette; fixed emerald independent of system is not the agreed invariant. Home alone does not qualify light/dark/system, dialogs, overlays, Browser or accessibility.
- **Home icon:** source uses launcher foreground artwork and enlarged centered shared slot. e583 Home looked centered and colored. Historical strict launcher-artwork mismatch remains unresolved; source reuse and that screenshot do not close it.
- **Integrations:** source supplies installed app icons and descriptions bounded to 500 Unicode code points/512 UTF-8 bytes, preserving identity/disclosure. Populated rows, icon fallback, long/multibyte descriptions and approval/accessibility layout remain unobserved on this candidate.
- **Chromium:** source supplies missing Root/Shizuku, checking and no-browser feedback without selecting an unavailable provider. Actual no-grant/repeated-tap/announcement and unchanged draft/Apply behavior remain unqualified.
- **Cloudflare:** editable inputs are connector token, public HTTPS origin and independent owner key. Source supports applied MCP URL + OAuth with advanced client ID/secret unset, fixed ChatGPT CIMD, S256 and strict redirect/resource/client binding. Packet reviewed PASS/staged71635; the subsequent attempt below reached public Settings checks only. No current credential writes, Apply, Start, discovery/consent/MCP call or normal Stop evidence. Historical helper failures preceded these actions; they do not establish OAuth defects.

Native tree matches retained 43 passing host fixtures; canonical-origin fix and 29 historical JVM model/transaction passes remain source-bound. Bounded reconciliation found no new concrete security defect. Storage is app-private, not an application-level encrypted vault. Migration does not guarantee older-binary rollback. Active recovery and no-resurrection after Stop remain open.

**CM offline** per retained receipt; current performance run **not run**. Whole-UI, OAuth, Stop/recovery and sustained performance acceptance remain open.

Additional public working evidence: `ROOT_STATUS.json`, `CM_CONNECTION_01.json`, `CLOUDFLARE_SECURITY_RECONCILIATION.json`, `LATEST_REQUIREMENTS_SOURCE_AUDIT.json` plus mandatory `LATEST_REQUIREMENTS_SOURCE_AUDIT_CORRECTION.json`. Older `EVIDENCE_GAPS.json` is historical where identities/build status differ. CF binding: `/workspace/.tmp/control-cf-k1-normal-ui-20261126/FINAL_BINDING_REVIEW.json`; install/Home/close: that directory's `ROOT_INSTALL_AND_CLOSE_REPORT.json`.

## Durable checkpoint and next work

Public seals and bounded reviews are copied without modification into [the checkpoint](https://github.com/SmallThingz/control/blob/104ec7f8dc2fc20f29a07e51f58d18268c2f0b54/docs/qa/20261126-control-k1-release-checkpoint/README.md); its manifest binds every copied byte. The [previous handoff](https://github.com/SmallThingz/control/blob/104ec7f8dc2fc20f29a07e51f58d18268c2f0b54/docs/qa/20261126-control-k1-release-checkpoint/prior-handoff.md) is preserved verbatim.

The exact current QA lint report matches the retained report. Release has 150 common findings, drops the QA-only profileable warning and adds a missing monochrome launcher resource warning; both total151. No warning was suppressed, no contrast/palette decision changed, and source review is not runtime acceptance.

The current performance packet is reviewed and staged (72046/0), with fresh admission and fit intentionally absent. No performance workload has run on this candidate; historical budget failures remain open. CM connection check on26November remains disconnected. USB success cannot be relabeled CM success.

Next: complete the fresh Android Cloudflare UI/tunnel/URL-only ChatGPT OAuth/read-only mode/normalStop sequence; complete whole-screen and accessibility evidence; measure unchanged sustained workloads against an equivalent baseline and existing budgets; resolve remaining council dissent before any production-readiness claim. Preserve live production transport and installed data.

## Subsequent Cloudflare UI attempt

Fresh e583 Home launch72429 and Settings lookup72450/click72460 completed with exit0; disabled Apply was observed at72474. Root spent the original60-second window on these serialized checks and attempted renewal after expiry. No provider selection, credential-field baseline, private input, Apply, Start, tunnel or OAuth occurred. A fresh cleanup-only claim closed exact task37995 at72506/0, released successfully and returned the phone31721. This is a partial public-UI result, not a Cloudflare pass or an app failure. [Exact public receipts and the root record](https://github.com/SmallThingz/control/blob/104ec7f8dc2fc20f29a07e51f58d18268c2f0b54/docs/qa/20261126-control-cf-k1-attempt01/ROOT_ACTUAL.json) preserve this planning failure and successful cleanup. A future turn must use a new context and untouched ledgers, following the [current coordination policy](coordination-policy.md): UI claims default to and cannot exceed60 seconds, renewals cannot exceed60 seconds, and the total lifetime is capped at300 seconds from the original start. Renew before expiry and reserve cleanup time; installation and non-UI commands do not require a UI lease.

## Second Cloudflare attempt and connection-route correction

Fresh120-second native claim73502, launch73511/task38002, Settings lookup73525/click73534, disabled Apply73544 and absent Undo73551 all completed. Capture73566 showed Theme Auto/Light/Dark and provider ChatGPT/Cloudflare. Root host/image handling exhausted120 before provider query; no provider selection, editor baseline, private input, Apply, Start or tunnel occurred. Fresh cleanup-only close73604/0 and release73613TRUE/FULL31835 completed. The [exact public record](https://github.com/SmallThingz/control/blob/104ec7f8dc2fc20f29a07e51f58d18268c2f0b54/docs/qa/20261126-control-cf-k1-attempt02/ROOT_ACTUAL.json) preserves this second planning failure without attributing it to Control. A bounded public-prefix orchestration is being prepared to reduce model/tool round trips while retaining per-step live ownership, original receipts, failure stops and cleanup reserve; it has not run.

The existing private plugin package is preserved, but its actual web detail offers desktop-open and it is absent from the web connections list. The custom-MCP web form is unsubmitted; package creation is not OAuth connection. No credentials were read or entered.

Major-UI/theme/artwork source and artifact binding passed independent bounded review;120 files staged73296/0 and original external mapping verified73303/0. Fresh fit/admission and execution remain absent. Rendering source review found two conditional repeated-measure/preparation paths and retained texture caches; neither is a measured bottleneck or current performance result. Production readiness remains NOT ACCEPTED.

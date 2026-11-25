# Control UI refresh — 25 November 2026

Latest theme source is `f455318412d75ce5c447ac4bf2ea5413ef16508e` / shared UI `5949013252bba420ffde68be3215fb3729551add`, based on Reverb-consumed `43862a04`. It includes the responsive browser fix, larger centered canonical launcher foreground, Chromium unavailable-state feedback and bounded integration descriptions. The exact shared AMOLED/grain preset is used without a custom green tint or contrast rewrite. Retained-overlay propagation is the remaining source correction before the combined build.

The preceding browser-only source `5a38ccdf` / library `5e6193e` has now built, signed and passed the strengthened actual-pair ABI/access audit: app `3ca69012` and test `752fb039`. Its manual packet is reviewed and staged but not executed at this checkpoint. Installed corrected f2 `88e032bb` passed bounded startup/Home/Settings, and then exposed the Browser defect addressed by 5a38. Theme recreation, real-page preview and performance remain unverified. [Exact checkpoint and retained evidence](qa/20261125-latest-theme-refresh/README.md). **Production readiness is not accepted.**

## Required behavior

- Consume the latest published shared UI baseline and retain its fixes while adding the shared components needed here.
- Transition between Home, Settings, onboarding and Browser, and between nested browser screens. Respect disabled system animations and clean up interrupted transitions.
- Show the launcher artwork on Home at a readable size.
- Make Start and New tab prominent bottom-attached actions with rounded top corners, safe system-bar handling and no content overlap.
- Give the browser a distinct address field, top-aligned page previews and an anchored tab-close action.
- Group missing permissions into a compact notice above page content, with direct actions and no granted-permission checklist.
- Align headings with component edges, pad selector labels and show installed-app icons in integration rows.
- Apply Light, Dark and System appearance consistently, including recreation and auxiliary screens.
- Explain Cloudflare setup and how to connect the public MCP endpoint in the client.

## Ownership and verification

Root integrates app changes and serializes commits. Parallel workers own shared-library integration, browser UI, permission notices, integration rows/spacing, Cloudflare guidance, theme behavior, shared frame/action/motion components, regression/build work, route review and CM QA. CM is operated only by Averroes after fresh device handoff; root does not issue competing CM actions.

The intended visual QA viewport is the user's wide floating window: 1560×1220 logical pixels at the existing 0.7 scale (about 538×421 dp at 464 dpi). Preserve any newer user adjustment. Verify the short-height layout as well as narrow layouts, long text, keyboard visibility, navigation and theme restoration.

No production-readiness claim is made by this document. Candidate hashes, validation results and remaining limitations will be recorded after integration and testing. Existing sealed outline fixtures and partial exports are preserved; this UI work does not rebuild or reseal those artifacts.

## Integrated source

The initial shared UI pin `8cd954dfe5c7c102f0dc70a5eb3faaee3a78c172` descends from the published/Reverb-consumed baseline `fbb3445f89dc0881351ef43771f833c2c8a12624`. Its follow-up `5c443299e9c7a2917222850431cc4ebec5e7e8e9` removes only the Theme selector's outer 16dp horizontal inset, preserving internal chip padding and all 19 earlier owner paths. Both are published on `codex/control-ui-library-integration-20261125`; library main is unchanged. The new pin's fresh published fetch and all 1,022 input hashes passed (manifest `829311189e13e87439ae6dacfd331d1c9c5f82f0cdfee411cf3852039ae4fdda`).

App changes include integration icons (`62e0df51`), explicit theme resolution (`f5671453`), browser transitions/insets (`6d4c4291`), localized Cloudflare/plugin guidance (`89fa7564`), permission notice binding (`268529c0`), Home/frame integration (`d9741ca9`), request-overlay entry (`4e5d8fb3`) and the final library pin (`c435074a`).

The permission component's total height is bounded, including its outer insets; expanded text and actions scroll together. Home uses the launcher resource without a tint. Primary docks preserve button semantics, provide at least the shared 64dp action height when space permits, and carry the bottom safe inset separately from the action. Route motion does not capture the previous page's pixels; cancelled or disabled animations settle the view.

Theme choice remains a settings draft until Apply. Focused theme resolver tests passed (four cases); permission state/height checks passed (eight existing plus three new cases); the browser controls harness and locale checks passed in their implementation lanes. These checks do not replace the combined Android build or physical visual verification.

Cloudflare instructions distinguish the connector token from Control's client bearer token. They explain the documented authentication compatibility limit for adding the current bearer-only endpoint directly to ChatGPT, and link the current plugin connection instructions. See [Cloudflare setup](cloudflare-setup.md).

Initial build dispatch: isolated RD worktree `/mnt/downloads/dev/ai/control/.worktree/major-ui-qa-rd-20261125`, evidence `.tmp/qa-build-major-ui-20261125`, session `281474976710659`. Staging completed successfully and verified the app source, private cache preparation and all pinned library inputs. This dispatch is not a successful build result.

Initial JVM result: 108 tests passed with zero failures, errors or skips. Coverage includes PhoneTheme (4), Appearance (2), BrowserAddress (15), TabOverview (4), TabSwipe (8), PermissionPrompt (6), Fullscreen (4), ContentSettings (4), BrowserPreferences (4), and the retained Settings suite (57). The producer reports 48 tasks, 34 executed and 14 cached; the same build session continued into the Android compile/lint/package leg.

Combined Android leg completed successfully: full library/app compilation, explicit Android-test Java compilation, both lint models, `lintUiQa` and QA assembly. Lint reports 150 warnings and no errors. The unsigned QA APK is 34,594,774 bytes, SHA256 `7ebdf822217f9573f48f79c49e6ba913e0b29db4e0f750f26c2f66f141806f1f`. This unsigned artifact is not the deployment seal. The new physical regression source is separate and was not part of this initial build.

Initial signed manual-QA candidate: SHA256 `4b4397986b347e5d7185783aae8eb39d1678689944768675c0f40269450c8c8e`, 34,613,593 bytes, package `app.smallthingz.control.uiqa.cloud`, unchanged QA signer `52e99e059ac6720c9e09ff33766dca5eb90d97cead0ffa3566c60f18c7d01654`. Root verified the actual APK and eight local handoff descriptors. Signing/audit passed, source/mapping/DEX pairing passed, and no bootstrap credential asset is present. This candidate does not include the new recreation-test extension.

## Physical verification in progress

The initial signed candidate was installed once on the USB phone. The durable installer result records exit 0, drained output and `replacement_verified`; all seven public preservation checks passed (device, app UID, caller/focus, keyboard, external activities, observer and production samples). No UI launch or input occurred in this installation phase. This does not establish private-data migration, visual quality or performance. The root reconciliation is retained at `/dev/shm/control-major-ui-root-usb-install-reconciliation.json`; remote receipts are under `/mnt/downloads/control-usb-newui-c435-update-fit-prep-20261125-01/newui-c435-app-update-01/`. The phone was returned before preparing a new wide, short floating-window turn.

CM's separate manual admission stopped at `ime_input_conflict` before transfer, installation, launch or input. Its output reached closed EOF and the lane returned the phone. The previously observed foreign hidden QA task 8901 was not touched; its current absence has not been established. No CM visual acceptance is claimed.

## New regression APK pair

The reviewed physical regression and runner are integrated separately from the initial manual candidate. The finite theme transaction visits Light, Dark and System with exactly three normal Apply actions, four Activity generations in the same owned task, and restoration of the original selection. Failure records restoration debt before cleanup; it does not perform an extra Apply or claim restoration from incomplete evidence.

Actual Android compilation passed for the new test. Precise ABI generation used the actual app and shared-library JARs plus 56 compiled test classes, producing 126 exact retained types (189 added lines, no blanket keep rules). The generator's optional target-JAR support retains strict missing-definition diagnostics. Initial analysis rejected an inherited JVM informational banner; the same analysis passed with that environment variable unset, without weakening diagnostics or recompiling.

The QA app/test pair build at producer `99a81e7e5e37f3ece796a80edb4e7184547bb99e` completed successfully (terminal 0/chunk 1608), including lint and the actual APK-pair ABI check. Both APKs were signed and audited: app `06b8e8ce96a2c0636caf64df59383c058294f1543dc08f6b5661b07bd6dc510b` (34,646,434 bytes), test `42b56e612d903d479642f8d241a4f476ab0c2d7c19cd7eb1088593caf6384275` (889,633 bytes). Root independently verified both files and all 14 handoff descriptors. This immutable pair admits only the older tall CM geometries and has not executed on a phone. The initial `4b439` manual APK must not substitute for its test target.

The reviewed geometry descendant adds only four major-UI profiles: 1560×1220 at 464dpi/display 0 with rotation 0, 1 or 3 (dimensions not swapped), and 1000×782 at 421dpi/rotation 0/display 0. Legacy IME/performance profiles and all ownership/recreation guards remain unchanged. The retained 400 focused controls passed; this is policy admission, not proof of runtime fit. Combined producer `a35e859cfaa412283e73162452669cdff33a28ff` includes this descendant and the Theme spacing fix; root independently compared all relevant app/test/build/pin inputs with `3c79b578` and found no differences.

## Actual small USB window observations

The first manual turn used the initial `4b439` APK and a distinct helper `5fb14ee5c6f9d00eb6b5999670fe769b8655396bc2ea7d9a4ae0f564bd730cdd`. Actual AM/WM/Input observations agreed on logical and physical bounds `(40,300)-(1040,1082)`, 1000×782 pixels at 421dpi/rotation 0. This is about 380×297dp, a smaller viewport than the preferred CM window; no scaling or CM-equivalence claim is made.

Root viewed actual Home and Settings screenshots. Launcher artwork, the grouped two-permission notice and the bottom-attached Start action were visible. Home → Settings → Back completed; no Start, Apply, permission response or settings edit occurred. Root found the Theme row inset 42px farther than Provider at this density, leading to the shared three-line fix above. Lower settings, browser screens, expanded notices, complete scrolling access and performance were not verified by this turn.

The positively owned task 37401 was removed once. Closure terminal 0/chunk 2987 verified caller/public-sample restoration; the native claim was released successfully and actual return published as topic message 25904. Home PNG SHA256 is `b2560d2ea75e7cf5dab43bdec2f8424033b73b3e17b8999abb19d36794bfc3e1`; Settings PNG is `4898a44288d0b82e16cae44f24a188b0a8847794752b8128b726cbeff9b647d9`. Original capture fields remain `manual_visual_fit=false`; these bounded visual observations do not rewrite them into blanket acceptance.

A second independent CM admission stopped at the still-present foreign hidden task 8901, before any transfer/install/input. It reached terminal 1/closed EOF and actual return 1714. The task remains untouched; no further automatic retries are planned.

## Combined candidate: startup failure and completed cleanup

Producer `a35e859cfaa412283e73162452669cdff33a28ff` / library `5c443299e9c7a2917222850431cc4ebec5e7e8e9` completed precompilation, fresh ABI-rule generation, lint and app/test assembly at terminal 0/chunk 4155. The 126-type rules were byte-identical to `423dada553af8f09ab52f16d77003d6628082d40d1c2b4a1b02a6641418d7d0e`; the earlier 108 JVM tests were retained, not rerun. Lint retained 150 warnings. The initial setup attempt failed before compilation because its file-set comparison included non-build files; that failure remains preserved.

The signed app is `e8f2a1dada76ecf0fa965197e927d2d9736a2be25935437dd02f155f6df55226` (34,646,434 bytes); the signed test is `be446846c9b8dd67b241ffb11cba193d46bb9fbe12edfdb7fd544ff962f09e42` (893,729 bytes), both using the existing QA certificate. Root independently verified both APKs and all 24 descriptors in handoff `d4faa1c41d6d624d93ff23e097ff44ae1f8cfb4b58c664d447a851666650c24d`. The presence-only signed-pair ABI audit passed; it did not check JVM/DEX access legality or execute the app.

The app-only USB replacement completed once at terminal 0/chunk 5374 with preservation checks passing. The previous observer APK remained installed; the new regression test APK was not installed or executed. One external floating launch then failed before Home appeared. The downstream observation `post_density_missing` is not the crash diagnosis.

The retained UID-scoped crash log is SHA256 `7b4d51507854049fbffc1b0e4520b532f3fb323641a27f9b9962c7b0961cee74` (6,587 bytes). It reports `IllegalAccessError`: `kotlin.collections.CollectionsKt__IterablesKt` is inaccessible to its subclass `qd`, during AndroidX Startup / OkHttp initialization before `PhoneActivity`. The builder's exact mapping and signed-DEX review identify `qd` as `CollectionsKt__MutableCollectionsJVMKt`, moved outside its package-private parent's package. A precise generated-rule correction and an inheritance-access regression check are being prepared. The failed APK and all earlier seals remain immutable.

The system error window and active QA Activity disappeared without operator input. Root then removed only the positively identified failed launch's remaining Recents task 37406, once. Terminal 0/chunk 5914 confirms QA absence and unchanged caller/focus, selected IME, external activities, target/observer identities and public samples. The cooperative lease was released successfully and actual return published as topic 26072. No tap, Start, Apply, permission change or relaunch occurred; no phone cleanup debt remains. A recent-only record caused an intermediate read-only endpoint check to hold before this removal; that failed check is retained.

The reviewed regression operator remains on runtime hold. Its source/host controls do not qualify the failed app. Browser behavior, theme recreation, short-window notices, real-page previews and performance still require successful physical verification with a corrected candidate.

Separately, source review found that active-session theme recreation reads `lastNonConfigurationInstance` too late in the lifecycle. The existing three-Apply regression has no active-session handoff coverage; neither the build nor that test establishes active-session preservation.

## Corrected source batch

Published `f2d8f4b7cbafbea53068a59754f070d4d6608b6e`, tree `063785042a61cafd1f67ae66056fae8d57e615fa`, combines three reviewed changes. `bfab1849` captures the incoming appearance session in `onCreate`, consumes its transient reference once during foreground restoration and clears it on destruction. Token validation, outgoing retention and settings persistence remain unchanged. This addresses the ordering confirmed in [Android 16 Activity.performResume](https://github.com/aosp-mirror/platform_frameworks_base/blob/android16-release/core/java/android/app/Activity.java#L8807). Nine existing ownership/recreation JVM tests passed; they do not compile or exercise the Activity itself.

`4da7366b` retains class access flags and rejects inaccessible direct superclass/interface edges across both app and test DEX declarations. The unchanged failed e8 pair now correctly returns exit 1 with exactly one such edge. `f2d8f4b7` derives eight exact class-only `allowshrinking` pins from the original target inheritance graph, preserving package access beneath non-public retained ancestors and stopping at public boundaries. All 126 original referenced ABI rules remain unchanged; no new package-wide keep, member wildcard or access widening was added. Nine guard checks and two additional generator checks passed. The regenerated rules are `01a138604f822072682fac42720c5d3834c3b496e10f68252a27a8b2a5f28ad5`, 19,175 bytes.

Independent source review receipts are `e9ed800d824a7a92a002a05fd7db3894692125123c7447a5d851f67c476300cd` for the lifecycle fix and `66153c1534fd89ed1784994dbaf7a5370437cfe8e392ab479a5903016118a0d1` for packaging. Root independently checked the frozen source/evidence hashes and integrated the exact commits.

The single new build was dispatched as session `281474976710657` / chunk 6796 into `.tmp/major-ui-batch-f2d8-01` in the isolated RD build worktree. It compiles the changed Activity and test sources, regenerates and compares exact ABI rules, runs lint, assembles both APKs and requires zero inaccessible parent edges as well as the existing ABI checks. The original 108-test suite is not being rerun. Dispatch is not a successful build or runtime result; failed a35/e8 and older 99 artifacts are preserved.

The corrected f2 build completed at terminal 0/chunk 7084. Fresh Activity/test compilation, lint, packaging and rule comparison passed. The signed app is `88e032bb281a5b044e56eca1882b06990b058406669a11c59b8a7bcadd8017b8` (34,646,434 bytes); its paired test is `be446846c9b8dd67b241ffb11cba193d46bb9fbe12edfdb7fd544ff962f09e42` (893,729 bytes). The test bytes are unchanged from a35, but this corrected pair has a new signed-pair audit: `18850608e74d09550db148197f941e81a8ff78bfb4d059683754fb5ded0c3a14`, with explicit zero inaccessible parent edges and zero missing symbols. Root independently verified both APKs and all 28 descriptors in handoff `e8a7e9649558837d18aeeba1e4e5a7bdf9681e5dec1d14066b6676971c639f1d`. Independent signed-pair review is `6b9099854ab5d33786e42b1c4b4b6fcd7de47644cc3042179e4f8cb243ba0998`. The corrected app has now executed on USB as recorded below; the new test APK remains uninstalled and unexecuted.

## Corrected f2 actual startup and bounded manual check

The app-only replacement completed at terminal 0/chunk 8534. One fresh floating launch reached Home at terminal 0/chunk 8745. Root viewed the retained Home crop: launcher artwork, the grouped permission notice and the bottom-attached Start dock rendered. The owned task was 37420 at `(40,300)-(1040,1082)`, 421dpi/rotation 0.

A pixel-bound Settings tap completed at terminal 0/chunk 8989. Root viewed Settings with Auto selected and Apply disabled; the Theme heading now aligns with Provider. No draft was changed. Back completed at terminal 0/chunk 9017 and reproduced the original Home RGBA hash exactly. This is a bounded static visual/navigation result, not a smoothness, full-scroll, browser or theme-Apply claim.

Owned closure completed at terminal 0/chunk 9035; its raw removal command drained both streams and exited 0. The receipt reports `owned_task_closed_and_samples_restored`. The cooperative claim was released successfully and actual return published as topic 26295. No Start, Apply, permission response or global setting change occurred. Observer 06 remains installed; the new regression APK has not run. [Public root evidence](qa/20261125-control-ui-refresh/corrected-f2-startup-home-settings.json) binds the retained descriptors without publishing screenshots.

Performance admission is still a separate gap: the current paired `be446846` PhysicalRunner admits performance only at the retained tall CM tuples. Its wide/short profiles are specific to the major-UI test. The old observer-06 USB full-100 packet is bound to c73 and a 1000×1600 window; no f2 compatibility proof exists for it. Do not substitute that packet, downgrade the observer or infer performance acceptance from the new UI run. Any later performance geometry extension requires an explicit reviewed test descendant while preserving the workload and thresholds.

Reviewed test-only descendant `9f89f1c7743c4ffb715e8c9b6946049397b281b7` (owner `fa7615ef`) adds a distinct `external-floating-perf-wide-short-v1` reference for exactly 1000×782 at 421dpi/rotation 0/display 0. Full artifact/whole-class/mode verification precedes this new parser; legacy and major-UI behavior remains isolated. The performance workload and metrics files are byte-identical to f2. Retained host controls passed 299 checks over 384 profile combinations, and independent review is `1c47683ef4f54224340b3ff8923097134153a70bb6b4f9c6a76f84d43bb02e52`. That test-only build was prepared but superseded before dispatch by the combined browser correction below. Its proposed reuse of app 88e is not the current build plan. The admission source remains included in the combined candidate; it does not qualify performance.

## Actual f2 browser finding and corrective batch

The fresh Browser turn reached the blank start page (0/chunk 10785) and tab overview (0/chunk 10808). Root viewed an actual layout defect: the tab card extends below the dock, with Close positioned inside the preview below its title and the blank placeholder low in the card. This does not satisfy the requested tab presentation. The New tab attempt stopped before input at chunk 10844 because exact owned pixels changed; retained-crop comparison found 3,498 differing pixels confined to the right scrollbar rectangle `(989,153)-(1000,471)`. No new tab was created and the consumed action was not retried.

One Back returned to the remaining blank Browser page, not Home, at terminal 0/chunk 10928. Owned task 37433 closed at terminal 0/chunk 10980 with samples restored and raw command output drained. Release returned INVALID_ARGUMENT, not a successful release; actual return is topic 26437. [The public observation](qa/20261125-control-ui-refresh/corrected-f2-browser-layout-finding.json) preserves that distinction.

Published library `5e6193e82c0ea20a705354b6277953e1ed9e8109` now budgets card height from the actual remaining scroll viewport and moves Close into a separate 48dp header action beside the title. The header remains readable when the viewport is too short; the preview shrinks to zero and the content remains scrollable. The staged 9f89 performance-only build was superseded before any compiler dispatch so this production-library correction and its legitimate geometry assertions can enter one combined build. Existing f2/88e/be artifacts and the failed input attempt remain immutable; no theme or performance instrumentation has run.

## Combined browser correction build input

Root source `2271210bd018f906dfe7efb2e601824ebeafa387`, tree `3e5dc6d1b83a4c92fcafc6639c8253cf1f6186d4`, integrates published library 5e and the single-file regression change from owner `7b10bfd8764d411298281ec999a072fe7be04d23`. The library manifest is `a13fc6ae6038fe9bd63cf888d095b3010d28b611015dd65d66713bd79fb1b3e9`, 141,804 bytes, with 1,024 inputs. The actual build owner reports fresh preparation and all input hashes passed at read chunk 12814.

The test checks separate title/Close targets, the full 48dp close target, preview placement below the header, actual preview image bounds, and the first-row budget above the footer. Detached local contexts cover 421dpi, font scales 1 and 2, LTR/RTL, equal-width tall → short → tall resizing and bottom insets. Existing three-Apply restoration, cleanup and performance workload code remains unchanged. These assertions are source-reviewed, not yet Android-runtime results. Library review is `2b6b8b07814d34b3b372ae98433cded7dfd5f68eaf6a76d6f317257e2abec04d`; final test review is `b34acf3f50e2df1d79cee7ce9a561f74ecf043a2498ba247a4f0e2121388b438`.

The first leg was dispatched once as session `281474976710657` / chunk 12759 into `.tmp/browser-tabs-2271210-precompile-01` in the isolated RD worktree. It stops after actual compilation and precise ABI generation. New referenced public members may legitimately change the generated rules; any derived keep commit must be integrated before final assembly. The final app and test will both use that exact combined source, not an 88e app with a newer test. The 108-test suite is retained without a broad rerun. All new artifact/profile bindings remain null until actual signing and strong pair audit. No phone action is part of this build leg.

The builder reports actual precompilation success at read chunk 13104: 4m17s, 70 tasks (22 executed, 9 cached, 39 up-to-date), including shared-library/app Kotlin, the new major-UI Kotlin test, explicit Android Java compilation and both lint models. Fresh ABI generation is still running. The new test is compiled, not run; no final assembly has dispatched.

Root integrated generated-rule child `5a38ccdfd2f7b6cc2e434dc83e23bed498898a4a`, tree `688316bd25d4f2e834896919c7563f019cb2534c`, directly on 2271210. The first leg ended naturally at terminal 0/chunk 13135. Only nine keep-file lines were added: `SequencesKt___SequencesKt.firstOrNull`, `NativeGroupLayout.getPointerContent`, `NativeSettingsRow.getTitleView`, and the referenced `ReverbBrowserPanelSettingRow` class. All 126 previous normal declarations remain; the new total is 129, and all eight access-preservation blocks are byte-identical. Rules SHA256 is `1717d926a42b86510fd4a5d3af25f5af381743dabc76b892908e4fbcadc5e6fa`, 19,550 bytes. Root verified all 14 frozen descriptors and independent review `5e9159f38cbd8ffc24bb77320d8f49ea2a7c6d57edfc7ba4b3604ecdc395cd4c`. The builder is authorized to assemble the exact same 5a38 source for both APKs. Final signed-pair access/symbol checks and physical verification remain required.

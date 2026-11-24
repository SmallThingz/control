# Onboarding regression: root execution plan, 2026-11-24

Prepared from source only. Root alone owns CM installation/instrumentation/UI;
Pascal owns the requested RD build. No build, CM/RD call, phone input, production
edit, cache deletion or new worktree was performed by this preparation. This file
does not authorize another build or automatically launch anything.

## Frozen inputs and exact scope

- Control app source: `10707630765ddbe92544a5a4858d6809295f4015`.
- Library: `e17bec64e38a2d4f1758f993dc1199a57b321a1a`, containing intrinsic-footer
  fix `ae8b6ae42dc3fa6b2db947f075c43f22ad8c31e5`, descended from b264.
- Confirmed class from the committed 167-line, 9076-byte source:
  `smallthingz.ui.components.ReverbPermissionOnboardingLayoutIntegrationTest`.
  SHA-256: `7c9862bf17601cc87b3cc2e56cc9127fee0c1f38fc45dbdef7bb5b85985eac62`.
- Exactly two methods, selected together as one whole class:
  `permissionContentRemainsVisibleAcrossContinueStatesAndQualifiedHeights` and
  `enlargedTextKeepsAVisibleScrollablePageAndIntrinsicFooter`.

Correction history is retained: the initial fixture `cb8dba2`, integrated as
library `d3b0473b2ec7e329c43b22192d22bb4710e8bf36` and Control
`5c64d65af2b6a039a06cbc12d9400651b2c29f99`, had 161 lines / 8632 bytes, SHA-256
`0fff2660de3db250322d86a2d139f900db4e46e0c34ab5d2e994a2749f683f08`.
Library e17bec6 changes only the test: bounds now start with `getDrawingRect`
before screen-coordinate mapping, accounting for the View's own scroll offset,
and an assertion keeps the compact viewport stationary after scrolling. The
production intrinsic-footer fix remains unchanged. The old fixture/receipts
remain historical; no old runtime failure or pass is invented or reassigned.
All current build/source/command bindings below use 1070763/e17bec6. The line
count is verified from the exact Git blob: **167**, not an assumed 169.

The test runs real Android View measurement/layout on the instrumentation main
thread. It creates NO Activity/window/display, performs NO input injection, and
requests NO permission. Its permission/Continue callbacks throw if called. All
permission rows are synthetic Off/requestable states; false→true→false readiness
is binding state, not an actual notification grant or OS-dialog transaction.

Case 1 measures fresh screens at 1220×1952 and 1220×1830, density 464, fontScale 1;
it checks viewport/footer separation, intrinsic action size, minimum hit bounds,
enabled/focusable eligibility, and full heading/permission-copy containment.
Case 2 measures 1220×930, density 464, fontScale 2, and checks scroll reachability,
unclipped enlarged label and stationary intrinsic footer. These are configured
test-context sizes, NOT current physical phone geometry or requests to rotate or
change device density/font settings. View visibility/measurement/focusability is
not attached-window focus, actual physical rendering, real permission flow, IME,
accessibility-service, performance, recovery or production acceptance.

## The runner/package distinction

Pascal's requested Control build can assemble the included library's
`:native-ui:assembleDebugAndroidTest`. Library `build.gradle` declares namespace
`smallthingz.ui` and runner `androidx.test.runner.AndroidJUnitRunner`. The expected
stock test APK is self-targeting `smallthingz.ui.test`; the ACTUAL emitted manifest
must confirm this before installation. Its usual output basename is
`kotlin-ui-debug-androidTest.apk`, but use the emitted output-metadata path, not an
old APK with that basename. No separate library application APK is expected for
this self-targeting instrumentation; confirm that in the manifest.

The historical standalone private-display build is a different artifact:
`docs/qa/20261124-cloud-probe/isolated.init.gradle` selects package/target
`smallthingz.ui.cloudqa` and `smallthingz.ui.cloudqa.CloudIsolatedRunner`. It applies
only when the Android library is the Gradle ROOT project; it does not automatically
configure Control's included `:native-ui` project. The retained old library APK
in `/workspace/kotlin-ui/build/outputs/apk/androidTest/debug/` is this cloudqa
artifact and is NOT the new regression APK.

At the frozen Control revision, `QaTestSelection` does NOT allow the new class.
Therefore do not run it via CloudIsolatedRunner, alter selectors to evade the
allowlist, or substitute an old cloudqa APK. This headless stock-runner route
needs no allowlist/source modification. If Pascal's actual manifest instead
names CloudIsolatedRunner/cloudqa, stop and reconcile the build selection with
root; do not silently install or switch runners. A future isolated-runner
admission would require its own reviewed harness change/artifact, outside this
plan. No `am start`, `monkey`, `connected*AndroidTest`, suite/package wildcard,
or default fullscreen launch is part of the headless invocation.

## Required RD build and transfer artifacts

Root must receive the completed existing job's receipts before any device step:

1. Exact library test APK plus SHA-256/size, `output-metadata.json`, merged/packaged
   manifest, signer verification and source inventory. Require exact e17bec6 main
   sources AND the test hash above, with before/after source equality and actual
   AndroidTest Kotlin/Java/dex/package tasks completed. A JVM pass or a uiQa app
   APK alone does not demonstrate that this test compiled or exists in the APK.
2. New signed Control `uiQa` app APK plus SHA-256/size, source/pin inventory, map,
   packaging audit and signer receipt. Its manifest must identify
   `app.smallthingz.control.uiqa.cloud`, release-derived/non-debuggable, no private
   bootstrap assets, expected version and QA certificate. Final439 remains the
   earlier failing candidate, not the rebuilt fixed app. Do not invent the new
   APK hash before the actual build/signing receipt exists.
3. If root also wants the existing actual-app private flow: an independently
   audited `uiQaAndroidTest` APK with package
   `app.smallthingz.control.uiqa.cloud.test`, target the QA app, runner
   `dev.aicore.app.phone.qa.ControlPrivateDisplayRunner`, matching signer, exact
   hash and shared-ABI evidence for this actual app/test pair. The stock library
   test APK is not this observer. Building only QA+libraryDebugAndroidTest does
   not promise that an app private observer was built.
4. Preserve build exit/log, failed attempts, toolchain identity, source trees and
   all signing/audit limits. Freeze the resolved library dependency against
   Control's `third_party/native-ui/source.json`. Do not reuse a build output
   overwritten later by another runner or another library snapshot.

Transfer only these bounded artifacts through root's established APK route to
the EXISTING phone staging directory
`/data/local/tmp/control-qa-active-recovery-20261124`. This is the explicitly
established phone-path exception; host scratch stays in `.tmp`. Do not invent
`/data/local/.tmp` or relocate/delete the existing staging area. Verify its owned
mode0700 boundary; metadata should be mode0600. No secrets/keystores/raw app data
are inputs. Rehash the staged bytes
against the RD receipt before use. The campaign stdout uploader accepts fixed
`.txt.gz` slots; it is NOT an APK transfer endpoint. No new tunnel or broad cloud
duplicate/build tree is proposed. Keep original receipts and APKs where retained.

Manifest/signature inspection is a read-only artifact step. With root's existing
SDK tools, the command shapes are:

```sh
sha256sum "$LIB_TEST_APK" "$FIXED_UIQA_APK"
"$AAPT2" dump xmltree "$LIB_TEST_APK" --file AndroidManifest.xml
"$APKSIGNER" verify --verbose --print-certs "$LIB_TEST_APK"
```

The input variables above are the actual received file/tool paths, not commands
to discover or run a build. Record the test APK's complete instrumentation list;
require exactly the intended AndroidJUnitRunner entry and self-target package.
Confirm the compiled class and two test methods from the retained build/dex
evidence. Hashes and source labels alone are not an executed JUnit result.

## Root preflight: identity, existing install, public samples

No whole-phone idle requirement applies to this headless test. Root still
coordinates exclusive ownership of the exact test package with other agents.
No one may replace/start that package concurrently. Do not interfere with normal
primary-user activity or attribute an observed primary change to this test.

Before install, root queries only the exact manifested test package, including
retained/uninstalled package state (`-u`), using the existing root backend:

```sh
/system/bin/cmd package list packages -U --user 0 smallthingz.ui.test
/system/bin/cmd package list packages -U -u --user 0 smallthingz.ui.test
/system/bin/pm path --user 0 smallthingz.ui.test
```

Parse exact package equality; suffix matches are not the target. Absence must be
established explicitly, not inferred from a command error. If installed or
retained, establish ownership/current use and public APK hash/version/signer.
Match the new APK's signing certificate and update compatibility BEFORE using
`-r`. Existing unknown ownership, unrelated tests, signer mismatch, incompatible
version, unresolved retained data or active use blocks installation. Never
uninstall/clear another package, replace it on a guess, use `-d`, or solve a
signer error by deletion. Existing test package presence is not a fresh-install
claim. Do not hardcode any historical UID, including 10709/10716 or library UID
10713; resolve the exact installed package UID anew.

The expected original QA certificate is
`52e99e059ac6720c9e09ff33766dca5eb90d97cead0ffa3566c60f18c7d01654`, but inspect the
ACTUAL new library APK signer: an RD debug keystore may differ. Matching a
previously retained app certificate must not be assumed for a new library APK.

Retain separate, completed public samples before install, after install, directly
before instrumentation, and after it: exact library/app/production package and
APK/UID identities, scoped process identities, primary window/IME point metadata
and production listener samples as available from root's reviewed collectors.
Store reduced/hash metadata, not unrelated UI contents, secrets or raw dumps.
Never query/inspect/signal RD PID21768, sweep processes, or probe production HTTP.
The historical reducer's allowed QA packages do not include `smallthingz.ui.test`;
do not label this run cloudqa to pass its argument guard. For this zero-display
run retain independent point samples without inventing an interval/display ID.

## Exact stock-runner headless invocation (root only; not executed)

Run only if the built and installed manifests both confirm package/target
`smallthingz.ui.test` and runner `androidx.test.runner.AndroidJUnitRunner`, the
actual staged/installed APK hashes match, and any existing package was reconciled.
Using the audited phone staging path chosen above:

```sh
/system/bin/pm install -r --user 0 /data/local/tmp/control-qa-active-recovery-20261124/library-e17bec6-androidTest.apk
```

Retain exact exit/stdout/stderr, then re-read installed public hash/package/runner/
signer/UID before proceeding. If the ACTUAL manifest marks `testOnly=true`, root
may include the required `-t` for this exact test APK and record that command;
do not add `-g` or grant app permissions. Unknown outcomes require read-only
reconciliation, not automatic reinstall. If the manifest is not the expected
self-targeting identity, the invocation below is blocked, not an invitation to
guess a component.

The `library-e17bec6-androidTest.apk` basename above is the proposed root-staged
alias for the verified new APK, not a claim that it already exists on CM.
Create a NEW mode0700 attempt directory under that existing phone staging area;
set `umask 077` before creating exclusive stdout/stderr/receipt files and verify
their actual mode0600. Where root uses the common wrapper, require Planck's
private-umask correction/receipt; its earlier default could create mode0644.
Keep the uploader's mode0600/0400 checks intact. This plan does not modify that
wrapper or use the campaign uploader for APKs. Root runs once and drains to terminal:

```sh
/system/bin/am instrument -w -r --user 0 \
  -e class smallthingz.ui.components.ReverbPermissionOnboardingLayoutIntegrationTest \
  -e disableAnalytics true \
  smallthingz.ui.test/androidx.test.runner.AndroidJUnitRunner
```

This is actual ART instrumentation; do not add `-e log true` (discovery-only),
`debug`, `package`, `testFile`, a method subset or additional classes. No Activity
launch, permissions command, shell input, IME change, capture or orientation
command accompanies it. Use root's Android environment; if invoked beneath
Termux Python, strip LD_LIBRARY_PATH/LD_PRELOAD only from Android child commands,
preserving the interpreter environment. Preserve stdout/stderr bytes to owned
files and separately record the command exit; do not rely on a truncated tool
response or replay an uncertain run. There is no added test-wide timeout/watchdog.

Require both exact method names, `numtests=2`, terminal **OK (2 tests)**, zero
failures/errors/skips, and complete terminal instrumentation/command status.
Fail/error/crash/empty/discovery-only output or a missing terminal receipt is not
a pass, even with shell exit0. Record actual duration as JUnit time only.

Expected runtime scope: no newly launched test Activity/window and no allocated
display. Standard AndroidJUnitRunner does not emit CloudIsolatedRunner's
`owned_display_released` phases, so do not require fabricated phase receipts or
claim their absence proves cleanup. Retain exact-package before/after public
task/window observations where root's collector supports them. Unexpected
Activity/window/display evidence requires investigation; never dismiss it by
assuming the class stayed headless. Do not force-stop or uninstall to manufacture
successful cleanup. Any later cleanup is root-owned and restricted to the
verified installation, preserving any pre-existing package and other work.

Report JUnit's two-case result separately from public-sample comparisons.
Primary changes are observations, not causal evidence or an automatic JUnit
failure; missing/changed samples leave their own isolation limit unresolved.
Conversely unchanged samples do not prove continuous isolation. No phone-idle,
physical-render, actual-grant or production acceptance claim follows.

## Separate normal app UI verification after the fixed uiQa build

Preserve final439's giant-Continue failure packet, earlier absence/reinstall,
current incomplete onboarding state and all failed launch/collector receipts.
The fresh-install UID10716 report is historical context, not a current guard.
Root verifies/signs/stages the NEW app, then replaces only exact
`app.smallthingz.control.uiqa.cloud` with `-r` after current ownership/signer/data
admission. Do not uninstall/reset data, set onboarding-complete preferences or
reuse final439's acceptance results as proof of the fix.

Physical verification is an explicit normal QA floating launch, independently
admitted by root with current geometry, placement, focus and input/capture-use
constraints. Use the established floating launcher with a freshly bound tuple;
no stale rotation-one binder, implicit fullscreen launch, forced rotation or
instrumentation launch is proposed here. Preserve first/settled visible evidence
of heading, all permission rows, reachable intrinsic Continue and actual fit;
images containing unrelated UI stay phone-only with hashes/ownership receipts.
This supplies the physical evidence that the detached regression cannot.

Normal notification dialog handling is separate: root identifies the QA package
and follows its normal visible Allow/Don't allow route, retaining the result and
return-to-focus evidence. Continue is disabled while a request is pending;
notification denial alone does not block Continue after the callback. Do not
grant accessibility/overlay/Termux/root/Shizuku, inject OS permissions, or clear
DE/grant state to force a dialog. No token, provider or Start action is required.

If root wants the actual-app PRIVATE flow as well, its existing contract requires
POST_NOTIFICATIONS already granted AND notifications enabled before any display
allocation. Obtain that state through root's normal QA UI, not a scripted bypass.
Leave onboarding incomplete if selecting the full fresh normal batch. Root may
first visually inspect the fixed page/resolve the dialog without pressing Continue,
then use the private flow. A completed physical onboarding cannot be relabeled a
fresh private fixture; use the separate normal-resume selection or leave the
fresh gate pending, without resetting data. A denial can still qualify a normal
physical Continue branch while blocking this grant-dependent private contract.

Once an exact app private observer is separately available/audited, the existing
smoke invocation is:

```sh
/system/bin/am instrument -w -r --user 0 \
  -e class dev.aicore.app.phone.qa.ControlAdmissionSmokeTest \
  -e controlqa_mode smoke \
  -e controlqa_contract control-normal-app-v1 \
  -e controlqa_app_sha256 "$NEW_UIQA_SHA256" \
  -e controlqa_test_sha256 "$PRIVATE_OBSERVER_SHA256" \
  -e controlqa_source_revision 10707630765ddbe92544a5a4858d6809295f4015 \
  -e controlqa_library_revision e17bec64e38a2d4f1758f993dc1199a57b321a1a \
  -e disableAnalytics true \
  app.smallthingz.control.uiqa.cloud.test/dev.aicore.app.phone.qa.ControlPrivateDisplayRunner
```

After smoke/owned cleanup passes on an actually fresh fixture, a SEPARATE invocation
changes only class to `dev.aicore.app.phone.qa.ControlNormalAppFlowTest` and mode
to `normal`. Require its complete normal phase sequence and cleanup; it performs
Continue→Set up later→Home, synthetic draft Undo/Back, recreation and preference
Apply/restore without granting overlays or starting a service. Preserve any
failure; this is not the library's two-test result. A prior observer may be reused
only after exact installed manifest/signature/hash and compiled-ABI review for
the new app; do not assume common-v8 is a private observer. App physical/private
observers share a test package, so any switch replaces that observer and must be
recorded separately. The physical IME runner expects completed onboarding/Home;
it is not a fresh-onboarding repair or automatic launcher.

## Evidence handoff and remaining gates

Deliver exact app/library/test commits; complete build result/source hashes;
actual APK size/SHA/signature/manifest and install receipts; exact command and
UID bindings; raw complete two-case stdout/stderr plus exit/status, hash and size;
public before/after sample receipts; and separate normal floating UI and any app
private-flow evidence. Preserve original failures and use a new attempt label
for new runs. New app/test APK hashes, manifest/signer compatibility, actual ART
result and normal UI/private outcomes are pending root/Pascal evidence here.

Source checks for this plan confirmed the pin and identical 167-line test bytes
between e17bec6 and the supplied source, two @Test methods and the main-thread-only
fixture. No Android test was compiled or run by this preparation. Static shell
syntax checking of the examples is not an Android/runtime result.

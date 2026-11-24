# Control normal-app private-display batch

Current evidence and installation boundaries are indexed in
[final evidence](final-evidence-index/README.md), with explicit
[pending acceptance gates](final-evidence-index/PENDING_GATES.md).
The procedure below is not a current-device or readiness claim.

Compilation and device qualification belong to root. This harness targets the
actual minified `uiQa` application, not the library fixture APK. Harness definitions
alone imply no pass; exact evidence is archived separately, including
[both private-v6 existing-history passes](private-v6/README.md) on app `9beca481…`.
Performance follows a successful normal-flow run; this harness contains no
performance benchmark.

## Artifacts and exact test selections

| Item | Required identity |
| --- | --- |
| App | `app.smallthingz.control.uiqa.cloud`, non-debuggable, release-derived `uiQa` |
| Test APK | `app.smallthingz.control.uiqa.cloud.test` |
| Build selection | `-PrcUiQaInstrumentation=true`; `-PrcUiQaRunner=private` is the default |
| Runner | `dev.aicore.app.phone.qa.ControlPrivateDisplayRunner` |
| Activity | `dev.aicore.app.phone.PhoneActivity` in the QA app package |
| Contract | `control-normal-app-v1` |
| Initial smoke | mode `smoke`, class `dev.aicore.app.phone.qa.ControlAdmissionSmokeTest` |
| Normal batch | mode `normal`, class `dev.aicore.app.phone.qa.ControlNormalAppFlowTest` |
| Explicit post-onboarding pending checks | mode `normal-resume`, class `dev.aicore.app.phone.qa.ControlNormalAppResumeTest` |
| Offline, empty history | mode `offline`, class `dev.aicore.app.phone.qa.ControlOfflineAppFlowTest` |
| Network, empty history | mode `network`, class `dev.aicore.app.phone.qa.ControlBrowserNetworkFlowTest` |
| Offline, one existing known public visit | mode `offline-existing-history`, class `dev.aicore.app.phone.qa.ControlOfflineExistingHistoryFlowTest` |
| Network, one existing known public visit | mode `network-existing-history`, class `dev.aicore.app.phone.qa.ControlBrowserNetworkExistingHistoryFlowTest` |

Each invocation accepts exactly one whole class and exactly the eight arguments
shown below. No method subset, package/test-file selector, filter, shard, debug
wait, or caller-supplied allowlist is admitted. Test analytics must be disabled.

The [existing-history selections](EXISTING_HISTORY_FIXTURES.md) preserve the known
public QA visit without changing the original empty-history tests. They require
their own exact fixture evidence; neither selection automatically accepts an
empty or arbitrary history, clears data, or opens the History popup.

`normal-resume` requires completed onboarding, empty loaded ChatGPT fields,
Apply disabled and the request preference false. It runs the pending recreation
and persistence assertions without resetting data or silently skipping onboarding
inside the original test. Its exact command, receipts and retained failure are
in [PRESERVED_WINDOW_ADMISSION.md](PRESERVED_WINDOW_ADMISSION.md). Its pass is
not a full normal-batch pass on the new revision.

`ControlQaContract` reads only the installed public app/test APKs and package
metadata. Before display allocation it verifies both supplied SHA-256 hashes,
exact packages and instrumentation target, target UID, non-debuggable target,
absence of splits, one matching current signing certificate, absence of the two
private bootstrap assets, and the QA notification grant/enabled state. Full
source/library commit arguments are recorded as **operator-supplied labels**;
they are not cryptographic proof of source provenance. Root binds them to the
audited APKs, R8 mapping and build receipt. Hashes identify both APKs, not just
the target; changing test source requires a new test APK hash.

## Root build/sign/install sequence (not executed by this change)

1. Finish the current build before starting another. Normal invocations leave
   the debug test model unchanged (`:app:testDebugUnitTest`) and disable app
   instrumentation APKs. Opt in with `-PrcUiQaInstrumentation=true` for
   `:app:testUiQaUnitTest` and `:app:assembleUiQaAndroidTest`; `:app:assembleUiQa`
   remains the app APK task in either mode. `rcUiQaRunner` accepts exactly
   `private` (default) or `physical`; supplying it without
   `-PrcUiQaInstrumentation=true` fails configuration. AGP generates one
   instrumentation entry per test APK from this selection. No custom androidTest
   manifest supplies an additional entry. Use the existing pinned Android
   tunnel/toolchain inputs. Preserve logs and actual output paths; historical
   worker limits and build watchdogs are not current requirements.
2. Sign app and test APKs compatibly with the same QA signer. The current
   `scripts/sign-preview.py` hardcodes release input paths; it does not select
   these artifacts. Root's signing workflow must explicitly use the uiQa APK,
   its R8 mapping and the generated instrumentation APK. No signing material
   belongs in this directory or the test arguments.
3. Audit the app with `scripts/release-audit.py`: exact QA `--package`, actual
   `--version` (currently `0.1.0-uiqa.cloud`), `--expected-certificate`,
   `--require-profileable`, `--current-control`, and uiQa `--mapping`. Inspect
   the test manifest: exactly one instrumentation named
   `dev.aicore.app.phone.qa.ControlPrivateDisplayRunner`, targeting the QA app.
   Verify its signer independently; the app
   auditor intentionally rejects test-only APKs. Record installed public APK
   hashes, package versions, UID and matching signer. Never attribute a previous
   APK's result to this configuration or source commit.
4. Install only the two QA packages. Use fresh QA app data, then pre-grant
   `android.permission.POST_NOTIFICATIONS` **only to the QA package** and verify
   notifications are enabled. Do not grant accessibility, overlay, Shizuku,
   Termux or root access. Do not change primary Control or its permissions/data.
   Fresh data is required: the batch asserts onboarding and empty credentials,
   and fails rather than resetting preferences/files to hide contamination.
5. Run the smoke alone. Preserve correlated isolation evidence and verify
   cleanup before authorizing the normal batch. Smoke leaves onboarding
   incomplete, so a successful smoke can be followed by normal without resetting
   its data. Normal completes onboarding; a repeat normal invocation needs a
   root-owned reset of **only QA data**, followed by the grant check again.

Physical IME binding/visibility has a separate runner build and procedure in
[PHYSICAL_QA.md](PHYSICAL_QA.md). It does not block the private smoke or normal
functional flow. To switch, rebuild `:app:assembleUiQaAndroidTest` with
`-PrcUiQaInstrumentation=true -PrcUiQaRunner=physical`, sign with the same QA
signer, and verify that APK's single physical instrumentation entry and actual
hash before updating the test package. Both builds share the same app/test
package IDs; installing one replaces the other. Archive signed APKs, hashes,
manifests and receipts separately before rebuilding into the same output path.
Switching runner changes the test APK/hash, not the QA app or its data; preserve
the completed private normal-flow state for the physical smoke. Reuse the audited
main app where applicable and check the shared ABI for each actual APK pair.

Root's existing device transport can run this command with audited literal
values substituted. The variables below are placeholders, not auto-discovery or
an instruction to contact a device from this workspace:

```sh
am instrument -w -r \
  -e class dev.aicore.app.phone.qa.ControlAdmissionSmokeTest \
  -e controlqa_mode smoke \
  -e controlqa_contract control-normal-app-v1 \
  -e controlqa_app_sha256 "$qa_app_sha256" \
  -e controlqa_test_sha256 "$qa_test_sha256" \
  -e controlqa_source_revision "$qa_source_commit" \
  -e controlqa_library_revision "$qa_library_commit" \
  -e disableAnalytics true \
  app.smallthingz.control.uiqa.cloud.test/dev.aicore.app.phone.qa.ControlPrivateDisplayRunner
```

For normal, replace only the class with
`dev.aicore.app.phone.qa.ControlNormalAppFlowTest` and mode with `normal`.
There is no orchestrator, global input injection or accessibility UI service.
The runner's only UiAutomation use is temporary `ADD_TRUSTED_DISPLAY` identity
with both no-accessibility-service flags. It never executes a shell command.

## Shared runtime ABI before device admission

`qa-app-proguard-rules.pro` preserves the exact shared dependency surface used
by compiled tests and their retained support classes. It is attached only to
`uiQa`; release shrinking is unchanged. Generate from the **existing compiled**
test snapshot and resolved runtime models, without Gradle (from repository root):

```sh
python3 -B scripts/qa_shared_abi.py generate \
  --app-model app/build/intermediates/lint_report_lint_model/uiQa/generateUiQaLintReportModel \
  --test-model app/build/intermediates/android_test_lint_model/uiQa/generateUiQaAndroidTestLintModel \
  --test-classes app/build/intermediates/javac/uiQaAndroidTest/compileUiQaAndroidTestJavaWithJavac/classes \
  --trace-jar /workspace/android-toolchain/sdk/build-tools/37.0.0/lib/d8.jar \
  --java /workspace/android-toolchain/jdk/bin/java \
  --android-jar /workspace/android-toolchain/sdk/platforms/android-37.0/android.jar \
  --output .tmp/control-qa-shared-abi-final
diff -u app/qa-app-proguard-rules.pro .tmp/control-qa-shared-abi-final/rules.pro
```

Review any rule delta, copy the generated `rules.pro` to the QA rules file,
then rebuild **both** QA APKs. Repeat generation after new test classes (including
physical tests) are compiled; an uncompiled source file is not in this snapshot.
`inputs.json` records hashes of the tool, SDK, models, dependency jars, compiled
test-class archive and rules. Preserve it and `trace.log` with build receipts.
The initial receipt is `.tmp/control-qa-shared-abi-final/inputs.json` (75 types).

Check the actual final APK pair, substituting its audited paths:

```sh
python3 -B scripts/qa_shared_abi.py check \
  --app-apk "$qa_app_apk" --test-apk "$qa_test_apk" \
  --android-jar /workspace/android-toolchain/sdk/platforms/android-37.0/android.jar \
  --output .tmp/control-qa-shared-abi-check.json
```

Require exit 0, `passed: true`, and zero missing types/methods/fields. This checks
all test DEX tables against actual app/test definitions and SDK stubs, with
inheritance and complete descriptors; references alone are never definitions.
It covers all compiled test classes regardless of runner selection. It does not
prove access/invocation-kind compatibility, reflection, service loading, Android
hidden API behavior or app flow. Five AndroidX hidden framework delegation
overloads and enumerated VM metadata annotations are reported separately. The
generator accepts only those SDK-stub gaps, three compile-only Error Prone
annotations and javac's desugared string-concat bootstrap; other missing runtime
dependencies fail generation. No runtime `dontwarn` or blanket app keep is added.
Actual smoke and normal-flow gates remain required after this static check.

## Admission and cleanup evidence

The display/admission code is adapted from the maintained
`../20261124-cloud-probe/src/smallthingz/ui/cloudqa/` harness. It retains the
Android-16-only gate, private/trusted/own-focus/no-primary-focus-steal flag checks,
target-UID ownership, 320×720 at 160 dpi, continuously drained ImageReader,
temporary permission drop, and handle plus unique-name cleanup verification.
Only the held display is released; recycled numeric IDs are not owned evidence.

`ALT_FOCUSABLE_IM` and hidden IME state precede `PhoneActivity.onCreate`; creation,
resume and submitted first-attachment parameters are checked. Every replacement
Activity from recreation receives the same policy. A framework-preserved root
requires a one-use identity transfer from a fully admitted, configuration-change
destroyed Activity. Its submitted parameters must already be isolated; only the
new wrapper is initialized before create, with no live-root repair. See the
[admission state machine and host tests](PRESERVED_WINDOW_ADMISSION.md).
Existing adjustment bits are retained, and the submitted `FLAG_SECURE` is copied
before replacement `onCreate`. Later security changes follow the app's privacy
policy; IME admission does not make that bit permanently sticky. Tests allow
one base Activity window only; the public in-process `WindowInspector` rejects additional visible
roots at checkpoints. That is a detection check, not a pre-show admission hook
for arbitrary dialogs, which this batch never invokes.

### Known primary-IME baselines for private functional runs

The operator's former hidden-only gate was conservative orchestration policy,
not an Android requirement or an invariant of this private harness. The accepted
bounded functional procedure permits either a **known shown or known hidden**
primary IME baseline. The QA window still requires its own `ALWAYS_HIDDEN` and
`ALT_FOCUSABLE_IM` policy, independent focus and disabled top-focus stealing.
All app/package, exact-selection, fixture, display/window, recreation and cleanup
guards remain in force. This does not admit physical input or real IME testing
on the private display.

Pinned AOSP Android 16 checks concern [window IME eligibility](https://android.googlesource.com/platform/frameworks/base/+/99b01a65cc4c104933788b3143285ab6bae65827/core/java/android/view/ImeFocusController.java#87),
[top-focus exclusion](https://android.googlesource.com/platform/frameworks/base/+/99b01a65cc4c104933788b3143285ab6bae65827/core/java/android/view/Display.java#374)
and [client/display focus ownership](https://android.googlesource.com/platform/frameworks/base/+/99b01a65cc4c104933788b3143285ab6bae65827/services/core/java/com/android/server/wm/WindowManagerService.java#8223).
They do not require the unrelated primary keyboard to be hidden. This source
contract is not proof of every OEM routing path.

For each bounded `offline`/`network` run, retain a fresh, correctly selected
no-launch control/baseline and before/during/after-cleanup metadata: display-0
focus and window identities; primary client UID/PID/display; selected IME,
token/display, shown/requested state and input/control/layer targets where
observable; show/hide/start-input sequence watermarks, outcomes and coverage.
Correlate runner phases using the correct uptime versus wall-time clocks. Follow
the [metadata procedure](../20261124-cloud-probe/README.md#metadata-minimization);
retain no primary text or screenshots. Unknown/mixed fields and incomplete
histories stay unproven. Equal endpoints cannot exclude a transient client
switch, and new primary events do not establish human causation or an exogenous
cause. No primary IME manipulation may manufacture a baseline or restoration.

Browser flows still call `PhoneBrowserView.hideAddressKeyboard()`, including
`WindowInsetsController.hide(ime())`. Do not erase these requests from analysis:
AOSP's [session/token check](https://android.googlesource.com/platform/frameworks/base/+/99b01a65cc4c104933788b3143285ab6bae65827/core/java/android/view/inputmethod/InputMethodManager.java#3983)
and [server hide admission](https://android.googlesource.com/platform/frameworks/base/+/99b01a65cc4c104933788b3143285ab6bae65827/services/core/java/com/android/server/inputmethod/InputMethodManagerService.java#3605)
do not substitute for observing actual request outcomes and routing. Report the
functional result, cleanup and routing limitations separately; this procedure
does **not** establish isolation success or production readiness.

The [archived 52e attempts 1–3](52e-integrated-candidate/README.md#offline-admission-attempts-and-open-work)
remain **not admitted**, with no offline instrumentation or JUnit invocation.
This prospective clarification does not relabel those dispositions, erase later
failures, or authorize retrying the current failed fixture.

Keep the established no-launch control interval and before/during/after primary
focus and IME identity/state/history metadata. Reuse the cloud probe's
`ime_metadata.py` procedure without retaining primary text or screenshots. Never
repair primary focus/IME state to manufacture a passing receipt. On drift or
timeout, root stops only the verified QA instrumentation/package and verifies
the held display and QA tasks have gone. Do not force-stop production Control
or disrupt live CM. Runtime OEM routing remains an acceptance obligation.

Success requires JUnit `OK (1 test)` with no failure/skip, the verified hash
receipt, `smoke_onboarding_ready` or **all** normal checkpoints below, followed
by `owned_display_released=true`, with no cleanup error and matching external
isolation evidence. A completion checkpoint alone is not a pass. Abrupt process
death can prevent the runner's finally block; absence of cleanup evidence is
not inferred success.

## Actual flow and independent observations

- `normal_onboarding_completed`: Continue → connection setup → Set up later →
  Home through actual app actions. No onboarding preference is seeded by tests.
- `normal_undo_restored_baseline`: edit both synthetic ChatGPT fields; Apply
  becomes enabled; Undo restores empty fields and disables Apply.
- `normal_back_discard_restored_baseline`: first local Back leaves the draft and
  Apply intact and exposes the complete localized polite live-region warning;
  second Back returns Home; reopening Settings shows the original empty values.
- `normal_recreation_retained_draft`: a real `Activity.recreate()` destroys the
  old Activity, admits its replacement on the owned display, retains both
  synthetic values, then permits Undo back to a clean baseline.
- `normal_preferences_persisted_across_activity_relaunch`: enable request
  notifications and invert the observed overlay preference; Apply must finish
  and return Home; destroy/relaunch Activity and observe committed choices with
  Apply disabled. Requests are never posted and overlay access is never granted.
- `normal_batch_completed`: restore both preference values through ordinary
  Apply, relaunch again, and observe clean persisted baseline/empty fields.

The driver resolves target string resource IDs at runtime and uses current
localized accessibility names, editor `hintText`, and checkable state through
public Android interfaces. It rejects missing/ambiguous semantics. Scrolling
uses only owned Android ScrollViews and their measured viewport; there are no
English text, pixel-coordinate, color, library-class-name or private-member
selectors. Async readiness/Apply/recreation use bounded condition waits. Field
values, node trees and pixels are never emitted in receipts.

## Explicit limits

Back invokes the app's public `onBackPressed()` fallback locally; Android 16
system/predictive Back remains untested. Set-text/click accessibility actions
exercise actual app callbacks but are not real IME, TalkBack or physical touch
evidence. The synthetic values are never applied as credentials. Secure windows
on this non-secure virtual output are not a pixel-readability test.

Relaunch destroys/recreates the Activity in the instrumented process: it is not
process death or cold startup. Delayed/failed storage reads and late-Undo races
are not deterministically injected. Hidden-provider validation, credential
Reveal behavior, About, dialogs/popups, browser, permission screens, SAF,
integrations, sessions, live requests, transport, transcript and performance
are outside this first batch. No production readiness or council pass follows
from this source or even a successful bounded run.

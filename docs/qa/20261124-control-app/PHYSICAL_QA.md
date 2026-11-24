# Actual-app physical-screen IME smoke

Source harness only. No device execution, successful IME binding, manifest
merge, APK build or production-readiness claim is implied by this change.
This selects a physical-runner build of the existing QA test package. Each test
APK has one AGP-generated instrumentation entry; the private-display runner,
its admission contract and driver are unchanged.

## Exact scope

The runner launches the actual `dev.aicore.app.phone.PhoneActivity` in
`app.smallthingz.control.uiqa.cloud` on display 0. It opens the actual Settings
screen through its public accessibility action, identifies the existing
ChatGPT editors by their localized semantic hints, and requires both fields to
be empty and Apply disabled. It focuses the real Tunnel ID editor and requests
the already-selected enabled IME using public Android APIs.

No replacement Activity/editor/view is installed into the hierarchy. After the
binding/visibility observation, the test calls `onCreateInputConnection` on the
actual QA editors and exercises their app-side protocol with synthetic text.
Existing nonempty fields fail admission; the test never clears or overwrites
pre-existing credentials. It does not reveal credentials, invoke Apply/Undo,
start a tunnel/session, persist the synthetic draft or change preferences. The
current enabled IME is accepted whether system-provided or third-party. No IME
is installed, enabled, selected or configured.

The first observation is **existing-IME binding and visibility**: the admitted
Activity is focused on display 0, the actual empty editor is focused in that window,
`InputMethodManager.isActive(editor)` is true, and that editor's root
`WindowInsets.isVisible(Type.ime())` is true. The selected enabled IME must be
unchanged before the request, after the binding observation, after the direct
app protocol and during final cleanup.
`isAcceptingText()` and the IME bottom inset are recorded as metadata; a floating
keyboard may legitimately have no bottom inset.

The second observation is **direct app InputConnection behavior**. The test
obtains a connection from the actual Tunnel ID editor and calls
`setComposingText`, `finishComposingText`, `setSelection`, `commitText` and
`deleteSurroundingText`. It checks exact synthetic text, composing-span bounds
and selection through app rebinding. Apply must become enabled after the edit
and disabled after the test removes its own synthetic draft. Both credential
fields must then be empty. A direct NEXT action must move focus to the Runtime
key editor, whose IME binding and visible IME insets are awaited. A connection
obtained from that editor must advertise DONE. Immediately before invoking DONE,
the test rechecks editor/window focus, active IME binding and visible IME insets;
afterward it requires hidden IME insets and an unchanged empty, unapplied draft.
An already-hidden IME cannot satisfy this transition check. Connections are closed
in `finally`.

Neither observation proves **genuine keyboard-driven composition or action-key
delivery**: the installed IME supplies the binding/visibility observation, while
instrumentation originates the composition/edit/action protocol calls directly.
The direct-protocol receipt explicitly reports
`physical_real_ime_composition_exercised=false`. Real keystrokes, suggestion
behavior, selection gestures, password reveal, TalkBack and keyboard latency
remain outside this smoke. The relevant
public APIs are [IMM.isActive](https://developer.android.com/reference/android/view/inputmethod/InputMethodManager#isActive(android.view.View)),
[WindowInsets.isVisible](https://developer.android.com/reference/android/view/WindowInsets#isVisible(int))
and [InputConnection](https://developer.android.com/reference/android/view/inputmethod/InputConnection).

## Admission and preservation

| Item | Identity |
| --- | --- |
| QA target | `app.smallthingz.control.uiqa.cloud` |
| Existing test package | `app.smallthingz.control.uiqa.cloud.test` |
| Build selection | `-PrcUiQaInstrumentation=true -PrcUiQaRunner=physical` |
| Generated runner | `dev.aicore.app.phone.qa.ControlPhysicalRunner` |
| Whole test class | `dev.aicore.app.phone.qa.ControlPhysicalImeSmokeTest` |
| Mode / contract | `ime-smoke` / `control-physical-ime-v1` |

Exactly the eight arguments below are accepted. No filters, method subsets,
debug waits, shards, injected intents, display IDs or caller-defined allowlists
are admitted. `ControlPhysicalContract` validates the complete physical
selection first, then passes an internal copied bundle mapped to the existing
normal smoke identifiers into `ControlQaContract.verify` solely to reuse its
artifact checks. It replaces contract/selection in the resulting receipt before
emitting anything. Only the original physical arguments reach AndroidJUnitRunner;
no private-display test or launch runs through this adapter.

The existing verifier still checks exact packages/target/UID, installed app and
test APK hashes, matching current signer, non-debuggable target, no split APKs,
no private bootstrap assets, and QA notification permission/enabled state.
Source/library revisions remain operator labels, not cryptographic source proof.

AGP generates exactly one instrumentation entry from the selected DSL runner;
there is no custom androidTest manifest. `rcUiQaRunner` accepts only `private`
(the default) or `physical`, and supplying it requires
`-PrcUiQaInstrumentation=true`. Root must inspect the actual test APK manifest
for the selected runner and exact QA target. The two runner builds use the same
test package and signer and replace each other when installed; they do not
coexist as two registered components. No new Activity or permission is declared.
The runner never adopts
shell identity, executes shell commands, injects global input, captures a screen
or reads external app views. Any UiAutomation request must include both
`DONT_SUPPRESS_ACCESSIBILITY_SERVICES` and `DONT_USE_ACCESSIBILITY`, preserving
the enabled CM/accessibility services. It grants no overlay, accessibility,
Shizuku, Termux or root capability.

## Root build and run

1. Follow the current `/home/a/AGENTS` device instructions: use CM's actual
   phone, no emulator; presume inactivity unless there is fresh direct activity.
   A stale reservation or old focus snapshot is not evidence of current user
   activity. The runner's current focus checks are input-ownership preconditions,
   not a user-activity detector or a new permission workflow.
2. Run the private smoke and normal flow using the private-runner test APK,
   built with `-PrcUiQaInstrumentation=true -PrcUiQaRunner=private` (or omit the
   runner property). Preserve that signed APK, hash, manifest and receipts under
   a distinct artifact path before the next build overwrites test output.
   Private functional qualification does not wait for physical-runner readiness.
3. Build `:app:assembleUiQaAndroidTest` with the existing pinned inputs plus
   **`-PrcUiQaInstrumentation=true -PrcUiQaRunner=physical`**. Follow the
   [README](README.md) signing and artifact audits. Inspect this signed APK's
   manifest: exactly one instrumentation, named `ControlPhysicalRunner` with
   its full class name above, targeting the QA app. Keep a distinct artifact
   path and record its actual new hash; the private test hash cannot be reused.
   Recheck the shared ABI against the compiled test snapshot and actual APK
   pair. Record app/test source revisions separately when they differ. This
   runner-selection change does not change app code, QA ports or source keeps.
4. Update the existing test package with the compatible QA signer; preserve the
   QA app and its data from the successful private normal flow. Keep production
   Control/CM, its data, signer, permissions and services intact. Use the existing
   notification-only admission; this runner performs no permission grants.
   The physical smoke expects completed onboarding, the normal Home entry point,
   ChatGPT selected, empty Tunnel ID and Runtime key, and no pending settings
   draft. It fails instead of clearing data or changing providers. Switching back
   requires the separately built/audited private-runner APK and its own hash.
5. Substitute audited literal values in the command below. The new test APK
   needs its own actual hash; the previous test APK's hash is not valid here.
   Preserve the complete instrumentation result and receipts.

```sh
am instrument -w -r \
  -e class dev.aicore.app.phone.qa.ControlPhysicalImeSmokeTest \
  -e controlqa_mode ime-smoke \
  -e controlqa_contract control-physical-ime-v1 \
  -e controlqa_app_sha256 "$qa_app_sha256" \
  -e controlqa_test_sha256 "$qa_test_sha256" \
  -e controlqa_source_revision "$qa_source_commit" \
  -e controlqa_library_revision "$qa_library_commit" \
  -e disableAnalytics true \
  app.smallthingz.control.uiqa.cloud.test/dev.aicore.app.phone.qa.ControlPhysicalRunner
```

The class is automatic and does not wait for operator typing. Individual
asynchronous UI conditions have 15-second synchronization bounds. There is no
added overall run timeout, CPU gate or performance acceptance threshold.

## Required observations and cleanup

Require `OK (1 test)` together with the actual
`physical_actual_editor_ime_bound_visible` receipt. It must identify
`rc_tunnel_chatgpt_id`, scope `actual_app_binding_visibility_only`, display 0,
empty/focused editor, focused Activity, served editor and visible IME. Earlier
phases are `physical_artifacts_verified`, `physical_before_launch`,
`physical_app_window_ready`, and `physical_actual_settings_editor_ready`.
No text, node tree, screenshot or external editor contents are emitted.

Also require `physical_app_input_connection_protocol_verified` with scope
`direct_app_input_connection_protocol`, true composing-replacement,
selection/commit/delete, NEXT-focus, DONE-hidden-state and empty-draft result
fields, and `physical_real_ime_composition_exercised=false`. The binding receipt
alone is insufficient for the complete current smoke. The DONE result requires
visible IME immediately before the direct action and hidden IME afterward;
it does not establish keyboard-originated action delivery.
Receipts contain observation uptime; a checkpoint is not proof of uninterrupted
focus between main-thread operations.

The helper waits for laid-out, nonzero geometry before window-ready and reveal.
It rechecks editor/window focus immediately before each public IME show request.
It retains the present-tense Activity/window ownership checks and records a
bounded tail of own lifecycle/focus/attachment events. On an observed operation
failure, `physical_owned_operation_failed` and final results retain the failing
operation and pre-cleanup own-window state. The helper prohibits further input;
it does not refocus or retry through lost ownership. These diagnostics do not
identify an external focus taker or establish current human activity.

Final results must also contain `physical_cleanup_complete=true`,
`physical_ime_selection_unchanged=true`, and one owned Activity. Cleanup hides
the IME only if the helper has not failed and its original editor is still served
in the focused owned window, using that editor's own window token. It then
finishes/removes the newly launched QA task. If another window takes focus,
or the helper has failed, cleanup does not issue a hide against that keyboard,
inject Back, or restore an old external task. Nothing selects/restores an IME
or changes display policy.

Root should verify that the QA Activity has gone and CM remains usable. Missing
proof, changed IME selection, failure, interruption or missing cleanup receipts
is not a pass. Record the actual outcome; compilation alone supplies no runtime
or whole-task council verdict.

# Disposable cloud probe: admission-time IME isolation

This directory is the revised test-only harness, outside Control's build. It is a
source candidate, not device acceptance or a production-readiness ballot. Root
owns Reverb coordination, app builds and device operations. This harness change
does not modify the Control pin or the historical `.tmp/qa-runner/` copy.

## Historical evidence and diagnosis

The original Kotlin UI `8d4b1908494a0c8b950ba108cedfada3a26aed90` probe rendered
and locally clicked its own window. Its receipt reported display 234, UID 10703
and display release. Primary window/app and IME-client identities matched before
and after, but `mInputShown` went false → true. The supplied
`.tmp/8d4b190-evidence/cm-probe.txt` ends at `PROBE_AFTER_OWN_CLEANUP`; it does
not itself contain the subsequently reported return to false. Preserve that
distinction and all historical receipts.

Unchanged identities cannot attribute the transition. A primary editor can show
its IME without changing app/window/client. Conversely, a transient QA IME route
can restore the same primary client before the after-snapshot. Those are the
counterexamples to endpoint-only qualification.

The old runner installed window flags after synchronous launch returned.
[AOSP Android 16 ActivityThread](https://raw.githubusercontent.com/aosp-mirror/platform_frameworks_base/android16-release/core/java/android/app/ActivityThread.java)
resumes the Activity before submitting its decor and parameters to WindowManager.
The old placement could therefore miss initial admission. This is an exposure
window, not an established explanation of the historical transition.

`ActivityThread` calls `Activity.attach()` before the instrumentation create hook.
[Activity.attach](https://raw.githubusercontent.com/aosp-mirror/platform_frameworks_base/android16-release/core/java/android/app/Activity.java)
constructs/configures the PhoneWindow and its WindowManager; it does not submit
the base decor. Thus `getWindow()` is available to the hook before window add.
The post-resume check is still before `handleResumeActivity` submits that decor.
First attachment is corroboration, not the point at which policy is installed.

## Source changes

- The exact QA Activity receives `ALT_FOCUSABLE_IM` and `STATE_ALWAYS_HIDDEN`
  before `super.callActivityOnCreate`. `NOT_FOCUSABLE` is cleared to retain normal
  view/window focus; existing adjustment bits are preserved.
- Policy is checked after creation, before/after resume, and against the decor's
  submitted parameters at first attachment. `AdmissionRecord` requires preparation
  → resume verification → attachment; current good flags cannot excuse late repair.
- Exact QA Activities are tracked before creation can fail. Allocation and launch
  failures poison further launches and clean owned resources. Cleanup finishes only
  tracked QA Activities, even after wrong-display admission, and releases only the
  held display handle. Removal checks match ID plus unique name, not a recycled ID.
- Phase receipts contain own IDs/flags and sequence/uptime/elapsed/wall timestamps.
  PixelCopy still reads only the own fixture; the new probe retains dimensions and
  sample count, not an image. There is no global input, shell or device API added.
- The allowlist includes the single probe, the exact two wrappers, and the
  explicitly gated sensitive-modal / permission-focus selections below. Hover
  remains excluded. Android 16 is the only qualified platform-source target.

[ImeFocusController](https://raw.githubusercontent.com/aosp-mirror/platform_frameworks_base/android16-release/core/java/android/view/ImeFocusController.java)
checks window eligibility for IME focus; the relevant
[WindowManager flags](https://raw.githubusercontent.com/aosp-mirror/platform_frameworks_base/android16-release/core/java/android/view/WindowManager.java)
make `ALWAYS_HIDDEN` alone insufficient as isolation. These hooks cover the
Activity base window, not arbitrary extra Dialogs or system starting surfaces.
[AOSP starting surfaces](https://raw.githubusercontent.com/aosp-mirror/platform_frameworks_base/android16-release/libs/WindowManager/Shell/src/com/android/wm/shell/startingsurface/SplashscreenContentDrawer.java)
supply their own flags; OEM routing still requires runtime evidence.

## Local validation and cheapest decisive test

```sh
python3 /workspace/control/docs/qa/20261124-cloud-probe/tests/run_checks.py
```

This compiles all harness Java against cached Android 37/test APIs, then runs
platform-independent admission and metadata regressions. It downloads nothing
and creates temporary classes only inside this directory. It does not build an
APK, run Android instrumentation, or contact a device.

The cheapest admission counterexample is a window repaired only after attachment:
host tests reject late preparation, missing preparation/resume, and flags removed
before resume/attachment. Normal focus cycles remain permitted. The future probe
asserts complete admission evidence before rendering and before its local click.

For later authorized runtime qualification, use one fresh single probe with
correlated metadata; do not blindly retry the old probe:

1. Root verifies the rebuilt APK hash/package/target/runner and exact class
   selection, holds current device ownership, and supplies an external timeout
   with cleanup restricted to the verified QA package. Never restore, hide, show
   or otherwise manipulate the primary user's IME to manufacture a clean result.
2. Capture a short no-launch control interval and a baseline immediately before
   launch. Retain only primary window identity/UID/display, IME client UID/PID/
   display, shown state, current IME target/control identities and history
   watermarks. Derive this installation's QA UID; do not reuse historical 10703.
3. Correlate `display_created`, `before_launch`, `prepared_before_onCreate`,
   `verified_before_window_add`, `first_attach`, `launch_ready`,
   `own_frame_verified`, `own_local_click_verified`, `before_cleanup` and
   `owned_display_released`. Show/hide/start-input histories use uptime; tracker
   history uses wall time. Do not compare those clocks as if interchangeable.
4. Capture metadata immediately after the run and after exact owned cleanup.
   Require the created display ID/name and owned Activities/windows to disappear.
   `owned_activities` counts tracked objects, not confirmed destruction.
5. Inspect new show/hide AND start-input history. Any QA UID/display/package or
   QA request/control/target window implicates this path regardless of unchanged
   primary endpoints. An external primary UID/display request supports an external
   requester, not proof of human causation: an app request or focus-restore
   consequence can have that origin. Correlate origin/reason/target and timing.

Missing/overwritten histories, unsupported OEM formats, clock ambiguity or an
unattributed visibility flip remain unresolved. Unchanged endpoints also cannot
exclude a transient. An idle phone is not the default prerequisite: preserve
normal primary-user activity and correlate bounded, separately drained metadata.
Only choose a controlled quiet interval if a specific remaining ambiguity needs
that experiment; do not add invasive capture or automated retries.

## Metadata minimization

`ime_metadata.py` is an offline stdin reducer with no device/shell access. Root
can arrange transient collection through it; do not persist raw dumps for later
analysis. It emits numeric routing/client IDs, window identity tokens and exact
QA membership, history sequence/timestamp/reason and tracker type/status/origin.
It drops external packages, window titles, editor fields/options/labels and
tracker tags. No text buffer, screen, UI tree or raw logcat is needed.

Invoke `python3 ime_metadata.py` on the transient stream. To compare intervals,
pass `--before` containing already reduced JSON plus `--qa-uid`, `--qa-display`
and `--primary-uid`. Select the exact owned fixture with `--qa-package`:
`smallthingz.ui.cloudqa` (the default library fixture) or
`app.smallthingz.control.uiqa.cloud` (the Control app QA fixture). No other value,
prefix, suffix or whitespace variant is accepted; errors do not echo rejected
values. Selection is passed explicitly through current-window and every history
parser; only the selected package matches. No global package setting is mutated.
New snapshots retain that allowlisted selection. Before/after selections must
match: old snapshots without a selection belong to the default library fixture
and cannot be reused as the Control app baseline. Take a fresh minimized baseline
for the chosen fixture; do not edit or reinterpret archived receipts.

The output reports observations and explicitly leaves
`isolation_acceptance` as `not_established`; missing history coverage is unproven.
It never emits `allowed_exogenous: true`. Current QA targets/clients and historical
QA routes override external-primary SHOW evidence. Unknown target changes or a
history-observed target detour remain unattributed even when endpoints recover.
External-primary SHOW is a requester observation only, never an isolation waiver.

Endpoint comparisons are separate from attribution. `endpoint_state_change_observed`
reports a detected change among the compared endpoint groups. `state_comparison`
reports `changed`, `unchanged`, or `unproven` for recognized display-0 client
UID/PID/display identity membership, `mCurrentFocus` window membership,
`mFocusedWindow` membership (separately named `focused_window`), shown state,
and each of the four legacy IME-target keys. Missing/unrecognized observations,
truncated compact state, or unlabelled multiple shown-state rows remain unproven.
Enumeration order and duplicate identities do not manufacture a change. Focus
identities are not themselves display-qualified: the collection source must
establish that a focus entry belongs to the primary display.

Root's transient format checks found repeated `mFocusedWindow` rows across
client/service/display output, including two unrecognized non-Window values and
one Window object. This field is not treated as an alias for `mCurFocusedWindow`
or any missing `mIme*` target. `state_summary.focused_window_coverage` counts all
recognized Window, null and unknown rows, plus selected-QA membership across all
rows even if details are truncated, with section/display qualification explicitly
false. That membership count is not an IME-route attribution. A mixed known/unknown
collection compares as `unproven`, even
when its recognizable Window identity changes. A recognized change with complete
rows is only an endpoint observation; this unqualified field alone does not
establish an IME route or QA attribution. No observed alternative WindowManager
target-field names are assumed. Missing `mIme*` fields still prevent complete
target comparison.

`target_change_observed` retains its narrower meaning: a current IME-target
comparison or a history-observed target detour. It does not compare current
clients, ordinary `mCurrentFocus`, or unqualified `mFocusedWindow`. Its false value means no such change was
observed, not that the targets were unchanged. `target_comparison_complete` is
false if any expected IME-target comparison is unproven. None of these fields
changes attribution, grants exogenous activity permission, or establishes
isolation. The error fallback preserves these diagnostics too.

These fields add no collection: they compare the already minimized identifiers
and emit fixed keys/statuses/booleans, without repeating window names, components,
external package names or editor data. The two allowlisted QA package selections
are the only package strings emitted. `compare_endpoint_state(before, after)` accepts raw
reductions or compact `snapshot` objects for offline endpoint-only review of
archived receipts. It cannot reconstruct discarded history or date a state
transition within a test. Preserve original receipts and label any later derived
analysis separately; see [ad9 metadata review](AD9_METADATA_REVIEW.md).

The parser accepts both `Window{hash uN title}` and the `hash title` returned by
[WindowState.getName](https://raw.githubusercontent.com/aosp-mirror/platform_frameworks_base/android16-release/services/core/java/com/android/server/wm/WindowState.java).
Only the hash and QA-membership bit survive; the bare form has unknown user ID.
Matching wrapped/bare hashes does not manufacture a target change. The parser follows AOSP
[SoftInputShowHideHistory](https://raw.githubusercontent.com/aosp-mirror/platform_frameworks_base/android16-release/services/core/java/com/android/server/inputmethod/SoftInputShowHideHistory.java),
[StartInputHistory](https://raw.githubusercontent.com/aosp-mirror/platform_frameworks_base/android16-release/services/core/java/com/android/server/inputmethod/StartInputHistory.java)
and [ImeTrackerService](https://raw.githubusercontent.com/aosp-mirror/platform_frameworks_base/android16-release/services/core/java/com/android/server/inputmethod/ImeTrackerService.java).
The tracker text dump does not expose its stored requester UID or `fromUser`;
those fields must not be invented. Metadata collection itself is not implemented
or executed by this seat; root remains the sole device operator.

## Bounded recorder protocol (schema 2)

The CLI now emits one compact JSON line, including its newline **at most 16,383
UTF-8 bytes**. It never slices serialized JSON. Each history is summarized from
ALL parsed records before discarding record details: counts, sequence/time bounds,
unknown-window/time counts, every QA relation's count/sequence/time bounds, digest,
and a stable clock-qualified watermark. Optional `--probe-start-ms` and
`--probe-end-ms` add exact known-uptime interval counts and QA relations. Wall-time
tracker rows are explicitly unplaced (`retained_events: null`), not reported as
zero probe events. No automatic timezone/clock conversion is performed.

`--before` accepts schema 1 or the new bounded schema 2. Baseline overlap requires
the same sequence and stable timestamp fingerprint; an absent, truncated or
rolled baseline does not become valid because a different earlier snapshot exists.
New-record QA summaries are computed before compaction too. This retains relation
counts even for an early QA event followed by thousands of external events.
Individual records are explicitly marked not retained; bounded output does not
claim complete per-event reconstruction. Oversized state arrays are counted and
hashed, with `details_complete: false`. A defensive budget fallback emits an
explicit error while retaining QA counts/time bounds, never a silently clipped
success. If critical metadata cannot fit, the command fails without a snapshot.

Persist and drain the baseline as a separate completed result before starting
instrumentation; drain each later snapshot separately too. A per-snapshot bound
does not make an indefinitely concatenated transport buffer safe. The earlier
64 KiB overrun is recorded in [ADMISSION_EVIDENCE.md](ADMISSION_EVIDENCE.md).
Use a window metadata producer that includes primary `mCurrentFocus`; absence is
reported by `primary_focus_present: false`, not interpreted as unchanged focus.
The narrower window-only dump used previously omitted it.

## Exact test selections

`cloudqa_mode=probe` accepts only `smallthingz.ui.cloudqa.CloudDisplayProbeTest`.
`cloudqa_mode=wrappers` accepts the existing exact credential/selector pair.
Those two historical selections also accept an absent mode for compatibility.

`cloudqa_mode=sensitive_modal` accepts only
`smallthingz.ui.reverb.ReverbSensitiveModalIntegrationTest` and requires
`reverb_sensitive_modal_exclude_ime=true`. Its confirmation and interruptor Dialogs
prepare and assert ALT/ALWAYS_HIDDEN before showing. The request panel is an
Activity-token `NOT_FOCUSABLE` subwindow, not a focusable Dialog or a global overlay.

`cloudqa_mode=permission_focus` requires `permission_dialog_exclude_ime=true`
and exactly these three comma-separated `class#method` entries, in this order,
each prefixed with `smallthingz.ui.components.NativePermissionDialogIntegrationTest#`:

1. `unfocusedPermissionWindowRejectsRetainedActionsAndFocusedActionRespondsOnce`
2. `activationKeyCannotSurvivePermissionWindowFocusLossOrRestoration`
3. `trackedEscapeCannotCrossPermissionWindowFocusAndFreshEscapeCancelsOnce`

The entire permission class is not admitted. Its selected fixtures route both
prompt and interruptor show through the pre-attachment IME helper. Missing/false
opt-in, arbitrary classes, extra methods, mismatched modes, `testFile` and `package`
selection sources are rejected. No combined/modal wildcard selection exists.
These are source-reviewed fixture contracts; root must freeze their actual library
revision and build the selected APK before runtime qualification.

`cloudqa_mode=semantic` requires exactly **one whole class per invocation**.
These four classes do not require the semantic IME opt-in; they were source-reviewed
at Kotlin UI `a8f1c7b86e6853b3a7c9abc4ba3adadd04f1fb98`:

| Exact `class` argument | Tests | Reviewed window/input scope |
| --- | ---: | --- |
| `smallthingz.ui.components.ReverbApplicationWidgetsIntegrationTest` | 2 | Detached measurement/binding only; creates no Activity or window and never requests input. |
| `smallthingz.ui.reverb.ReverbInformationIntegrationTest` | 4 | Existing fixture Activity; local link/toggle/permission/transfer callbacks only. No destination launch, actual grant or file transfer. |
| `smallthingz.ui.components.ReverbCommandRecordIntegrationTest` | 7 | Existing fixture Activity and a windowless full-text body test; owned list traversal, focus and accessibility actions. Command/output strings are synthetic; no commands execute. |
| `smallthingz.ui.reverb.ReverbControlScreenIntegrationTest` | 4 | Existing fixture Activity; synthetic credential editors disable IME-on-focus. Credential cleanup hides only through the focused fixture's own window token. |

For example, supply `cloudqa_mode=semantic` and
`class=smallthingz.ui.reverb.ReverbInformationIntegrationTest` to the existing
isolated runner. Every Activity launch above targets only
`NativeMenuAccessibilityTestActivity`; the windowless ApplicationWidgets class
does not allocate a display. All callbacks and input dispatch stay local to the
owned fixtures. The mode adds no Activity bypass, global input, system permission
request or external-app launch. It does not change admission, poisoning or cleanup.
The original four modes and their opt-in requirements remain unchanged.

The semantic mode rejects absent/wrong modes, method suffixes, whitespace,
duplicates, comma-separated classes (including two allowed classes), packages,
wildcards and all unlisted classes. The runner's existing rejection of `package`
and `testFile` arguments remains in force. No IME opt-in admits an unlisted class.

The following three classes additionally require
**`reverb_semantic_exclude_ime=true`** and the updated fixtures at Kotlin UI
**`f63cbe70df75a6d3b0f185c5f854fc825cc4bf12`**. The harness rejects an absent,
false or malformed semantic opt-in for these classes, even when either older
modal opt-in is true. They remain one-class selections, not a combined suite.

| Exact `class` argument | Tests | Interruptor path protected before show |
| --- | ---: | --- |
| `smallthingz.ui.components.ReverbBrowserPanelIntegrationTest` | 5 | `windowFocusLossCancelsPendingKeysAndDirectActions` |
| `smallthingz.ui.components.ReverbBrowserChromeIntegrationTest` | 6 | `popupFocusLossCancelsPendingKeysBeforeReadmission` (each loop iteration) |
| `smallthingz.ui.components.ReverbAppChoiceIntegrationTest` | 8 | `windowFocusLossRejectsDirectActionsAndRetiresThePendingActivationKey` |

For example, the exact runner arguments for BrowserPanel are:

```text
cloudqa_mode=semantic
reverb_semantic_exclude_ime=true
class=smallthingz.ui.components.ReverbBrowserPanelIntegrationTest
```

In all three fixtures, an absent or literal `false` argument preserves normal
platform IME behavior when run outside this isolated selection; literal `true`
opts into exclusion, and other values fail fixture construction. Every interruptor
Dialog uses the same local prepare/show/assert pattern as the existing modal
fixtures. Before `show()`, the helper rejects already shown/attached windows,
sets `ALT_FOCUSABLE_IM` and `STATE_ALWAYS_HIDDEN` while preserving adjustment bits,
and asserts both values plus clear `NOT_FOCUSABLE`. It checks the policy again
after show. Each Dialog is retained before the helper runs, so existing `finally`
cleanup can dismiss it after a failed assertion. Activity launches still target
only `NativeMenuAccessibilityTestActivity` through the isolated runner. No global
IME operation, production policy or Activity admission bypass is added.

The current app-choice implementation is `ReverbAppChoicePicker`. Both it and
`ReverbBrowserChromePopup` construct focusable `PopupWindow`s and set
`INPUT_METHOD_NOT_NEEDED` before their first `showAsDropDown`. In
[Android 16 PopupWindow](https://raw.githubusercontent.com/aosp-mirror/platform_frameworks_base/android16-release/core/java/android/widget/PopupWindow.java),
`createPopupLayoutParams` calls `computeFlags` before `invokePopup`: this combination
clears `NOT_FOCUSABLE` and sets `ALT_FOCUSABLE_IM`. Thus
[WindowManager.LayoutParams.mayUseInputMethod](https://raw.githubusercontent.com/aosp-mirror/platform_frameworks_base/android16-release/core/java/android/view/WindowManager.java)
returns false; this is an IME eligibility exclusion, not just a resize preference.
It does not protect a separate Dialog. The Activity hook cannot protect that Dialog
either, and no post-show flag repair would close its admission gap.

Root must freeze and build the updated fixture revision before selecting these
three classes. The harness argument cannot retrofit the immutable `a8f1c7b` APK,
which lacks the Dialog opt-in. Source checks verified all three Dialog paths,
unchanged Activity launches/test bodies, and existing pre-show popup policy.
Java host regression cases now cover the additional exact selections and strict
opt-in; they were prepared but not compiled or executed in this no-build sidecar.
The 17 original plus 19 newly gated test methods are source selections, not
instrumentation results or runtime isolation acceptance. No library pin changes.

## Build handoff and limitations

The init script now uses this maintained `src/`, not the archived `.tmp` copy.
Root can assemble the isolated APK against the exact reviewed library using
this init script and the existing cloud toolchain, then verify artifact identity.
Host Java compilation does not establish Android 16 behavior or APK correctness.

Real IME composition, TalkBack, actual touch/key delivery, hover, additional
dialogs, Control consent/lifecycle, app runtime, performance and release readiness
remain separate qualifications. The credential focus Dialog still needs its own
fixture flags. `CredentialFieldGroup.close()` hides via its own focused fixture
token, not a global hide; wrapper-run transitions still require attribution.
No device lease, installation, new probe run, or whole-task acceptance is claimed.

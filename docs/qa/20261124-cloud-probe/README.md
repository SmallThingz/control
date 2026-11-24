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
- The allowlist remains the single probe or exactly the two wrappers. Hover is
  excluded. Android 16 is the only qualified platform-source target.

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
exclude a transient. If metadata is insufficient, arrange an owner-controlled
quiet interval later; do not add invasive capture or automated retries.

## Metadata minimization

`ime_metadata.py` is an offline stdin reducer with no device/shell access. Root
can arrange transient collection through it; do not persist raw dumps for later
analysis. It emits numeric routing/client IDs, window identity tokens and exact
QA membership, history sequence/timestamp/reason and tracker type/status/origin.
It drops external packages, window titles, editor fields/options/labels and
tracker tags. No text buffer, screen, UI tree or raw logcat is needed.

Invoke `python3 ime_metadata.py` on the transient stream. To compare intervals,
pass `--before` containing already reduced JSON plus `--qa-uid`, `--qa-display`
and `--primary-uid`. The output reports observations and explicitly leaves
`isolation_acceptance` as `not_established`; missing history coverage is unproven.
It never emits `allowed_exogenous: true`. Current QA targets/clients and historical
QA routes override external-primary SHOW evidence. Unknown target changes or a
history-observed target detour remain unattributed even when endpoints recover.
External-primary SHOW is a requester observation only, never an isolation waiver.
The parser follows AOSP
[SoftInputShowHideHistory](https://raw.githubusercontent.com/aosp-mirror/platform_frameworks_base/android16-release/services/core/java/com/android/server/inputmethod/SoftInputShowHideHistory.java),
[StartInputHistory](https://raw.githubusercontent.com/aosp-mirror/platform_frameworks_base/android16-release/services/core/java/com/android/server/inputmethod/StartInputHistory.java)
and [ImeTrackerService](https://raw.githubusercontent.com/aosp-mirror/platform_frameworks_base/android16-release/services/core/java/com/android/server/inputmethod/ImeTrackerService.java).
The tracker text dump does not expose its stored requester UID or `fromUser`;
those fields must not be invented. Metadata collection itself is not implemented
or executed by this seat; root must validate the reducer against the device format.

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

# Fresh-process external floating runner

Prospective source contract, 2026-11-24: `external-floating-fresh-v2`.
Normal fresh QA instrumentation is authorized. Root records/closes its own QA
window first, preserves app data and the saved layout reference, and leaves
unrelated apps alone. **Do not use `--no-restart`.** Default AndroidX lifecycle and
cleanup are retained; there are no persistent-instrumentation/handler hooks.
The abandoned draft and hash receipt remain in
`.tmp/control-floating-no-restart-draft/`; it was never runtime-qualified.

## Contract and accessible non-UI tests

The physical runner accepts one additional string argument `controlqa_floating`:

```json
{
  "version": "external-floating-fresh-v2",
  "nonce": "FRESH_32_LOWERCASE_HEX_CHARACTERS",
  "reference_sha256": "SHA256_OF_ROOT_SAVED_LAYOUT_AND_FIXTURE_REFERENCE",
  "content_width_px": 1220,
  "content_height_px": 1952,
  "density_dpi": 464,
  "rotation": 0,
  "display_id": 0
}
```

Placeholders are deliberately invalid. Root supplies actual tags/hashes; neither
this file nor the code invents a qualified origin or scale. Root binds exactly one
saved reference before each run; the only permitted complete tuples are:

| Saved reference | Logical content px | Rotation | Density dpi | Display | Performance geometry argument |
| --- | --- | --- | --- | --- | --- |
| Portrait | 1220x1952 (about 421x673dp) | 0 | 464 | 0 | `controlqa_geometry=1220x1952@0` |
| Landscape | 1220x1830 (about 421x631dp) | 3 | 464 | 0 | `controlqa_geometry=1220x1830@3` |

The reference hash binds the saved layout/fixture artifact for the selected tuple.
The runner never selects a tuple from observed orientation, changes orientation
policy, or switches to the other tuple after admission. Mixed tuples and any
subsequent mismatch fail. New-task origin and scale remain independently
qualified; they need not copy or cover the prior user window. A different tuple
requires another prospective change. Performance requires the matching geometry
argument and unchanged matching configuration across baseline/candidate runs.

This v2 extension leaves f397's fresh-process lifecycle, ownership/disposal,
focus guards, and non-UI selection unchanged. The 11-test f397/v1 suite passed on
the actual device according to root's receipt; it did not qualify floating fit.
That receipt remains historical. The revised source and receipt checker require
v2 explicitly and do not reinterpret old v1 captures.

The new **11-test non-UI suite is actually selectable**, via:

- Component: `app.smallthingz.control.uiqa.cloud.test/dev.aicore.app.phone.qa.ControlPhysicalRunner`
- `class=dev.aicore.app.phone.qa.ControlPhysicalFloatingContractTest`
- `controlqa_mode=floating-contract`
- `controlqa_contract=control-physical-floating-contract-v2`
- Existing `controlqa_app_sha256`, `controlqa_test_sha256`,
  `controlqa_source_revision`, `controlqa_library_revision`, `disableAnalytics=true`
- `controlqa_floating` as above; **no** `controlqa_geometry` for this suite.

Use ordinary `am instrument -w -r` with these nine `-e` arguments. The runner maps
only an internal copy to the existing artifact verifier; AndroidJUnitRunner gets
this exact original class. This selection cannot arm `launch()` and creates no
Activity/task/window. Expected success is `OK (11 tests)`, zero owned Activities,
zero rejected creations, launch-contract/cleanup/unchanged-IME receipts true.
Source coverage includes late/duplicate/wrong-tag admission, task-vs-Activity
cleanup authority, both exact integer tuples, cross-tuple rejection even when
the observed tuple is independently allowed, hide/create/validate/reveal ordering,
and preserving app exceptions. **These Android tests have not been executed by
this worker.** Python receipt tests are separate synthetic tests, not that claim.

## Root's actual UI execution sequence

1. Compile/audit the new test APK and bind it to the actual QA app; run the non-UI
   suite first (still 11 tests; both tuples are exercised within that suite).
   Preserve the root preflight of saved data and unrelated apps. For a portrait
   preflight, bind the saved 1220x1952/464dpi/rotation-0 reference shown above;
   do not rotate the device to satisfy the landscape reference. A changed
   orientation after binding fails this attempt instead of selecting a fallback.
2. Start ordinary fresh physical instrumentation with the existing whole
   `ime-smoke` or `perf-active`/`perf-record` selection, verified artifact arguments,
   and `controlqa_floating`. Add geometry only for performance. Record all output.
3. An operator observing **`physical_float_launch_armed`** submits exactly one
   guide-qualified new-task launch, using the same nonce. The command shape is:

   ```text
   am start-activity --display 0 --windowingMode 5 -f 0x18000000
     -n app.smallthingz.control.uiqa.cloud/dev.aicore.app.phone.PhoneActivity
     --es controlqa_floating_nonce THE_SAME_NONCE
   ```

   This is a shape, not a fabricated bounds option or a qualified placement
   recipe. `0x18000000` is NEW_TASK|MULTIPLE_TASK. Do not launch before arming,
   launch twice, retry after timeout/failure, or leave a delayed launch pending.
   Root must qualify actual mode/initial placement/scale with the saved guide.
4. The runner withholds the app window before real `onCreate`, checks physical
   display, public multi-window (not PiP), **the one selected tuple**, delivers
   app `onCreate` exactly once, checks again, attaches the recorder, emits
   `physical_float_before_visible`, and permits app-window visibility. The
   individual creation rendezvous is 15 seconds, not an overall test timeout.
   Origin is observed, not forced. All input still requires current owned focus;
   later geometry changes fail. Nothing fights user/OEM minimization or focus.
5. Observe actual mode 5, visual rectangle/scale/coordinate space and first-frame
   fit externally. Preserve failures. Root checks app-data preservation and that
   the new task is gone afterward. QA cleanup cannot target another package.

Every observed QA Activity is tracked in this authorized fresh process. A fresh
task-root absent from the initial QA-task inventory is disposable even if its
creation was late, duplicated or lacked the nonce: it stays hidden and is removed.
An existing/non-root task never gains task-removal authority; its newly observed
QA Activity is finished individually. Rejected creation poisons further input
and remains a failed final launch-contract receipt. No new task is created by the
runner, and no fallback launch/resize occurs. The original IME/performance
functional checks and numerical budgets remain unchanged.

## Precise remaining limits

`Activity.setVisible(false)` withholds the app's main window, not necessarily the
system/OEM starting preview. The shell's mode-5 route and first-preview fit require
actual root qualification; public `isInMultiWindowMode()` alone cannot establish
freeform rather than split-screen. `am task resize` being listed in help does not
qualify a previsibility correction path. **No resize loop is implemented.** An
initial size mismatch fails instead of showing an incorrectly sized app window.
If the guide route cannot establish the right initial size, further fixture work
is required before a performance campaign. No production appearance is patched.

Instrumented launch now includes external operator orchestration and is not a
startup timing result. Original v3 fullscreen records remain historical. A new
floating campaign must bind the new observer, fresh-process operation, actual
baseline/candidate configuration and this contract before capture; no campaign is
created here and no existing failure/gate is reclassified.

Primary API sources: [Activity.setVisible](https://developer.android.com/reference/android/app/Activity#setVisible(boolean)),
[ActivityOptions.setLaunchBounds](https://developer.android.com/reference/android/app/ActivityOptions#setLaunchBounds(android.graphics.Rect)),
and [AndroidX monitor 1.8.0 source](https://dl.google.com/dl/android/maven2/androidx/test/monitor/1.8.0/monitor-1.8.0-sources.jar).

`check_floating_runner.py REVIEW.json --evidence-root /workspace/control` reviews
hash-bound receipts for UI captures only (not the non-UI suite). Input schema
`control-floating-review-input-v1` contains `reference` (the argument object),
plus relative `{path,sha256}` bindings `reference_source`, `transcript` and
`external_observations`. External observations include labelled fresh-process
proof, before/after QA task IDs, first-frame mode/layout/focus and independently
expected visual placement/scale with coordinate space. The synthetic tests show
field structure. Missing evidence and strict failures remain explicit. Output is
never physical/performance acceptance; exit 2 always denotes that limitation.

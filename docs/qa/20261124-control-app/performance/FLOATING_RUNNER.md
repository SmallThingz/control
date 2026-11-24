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

The preferred external launch is now the root-operated
[explicit-bounds helper](../../../../scripts/qa/ControlFloatingLaunch.md), whose
source is installed at `scripts/qa/ControlFloatingLaunch.java` without behavior
changes. The qualified v2 JAR SHA-256 is
`3a9b37d638a264ad6885de085af092ab3d44b8a0e8ed72ad1729aa64224a98a7`.
Its build/probe/staging instructions and official API/source references are in
that guide. This uses build-specific privileged APIs, including a hidden mode
setter; it is not a public-SDK-only launcher.

Root manually qualified a first-attempt normal-QA portrait launch on 2026-11-24:
logical `[0,250,1220,2202]`, 464 dpi, rotation 0, freeform; observed physical
`[0,250,854,1616]`, scale 0.7, normal focusable window, hidden IME. Root visually
verified readable content without clipping, before any input or correction.
These observations establish that manual first-layout result only. They do not
qualify an instrumented v6 launch, landscape, cleanup, or performance. Do not
reuse the manual task or freeze its observed origin/scale as future defaults.

1. Compile/audit the new test APK and bind it to the actual QA app; run the non-UI
   suite first (still 11 tests; both tuples are exercised within that suite).
   Preserve the root preflight of saved data and unrelated apps. For a portrait
   preflight, bind the saved 1220x1952/464dpi/rotation-0 reference shown above;
   do not rotate the device to satisfy the landscape reference. A changed
   orientation after binding fails this attempt instead of selecting a fallback.
   Before starting instrumentation, bind the helper digest, selected profile,
   current approved origin and screen-coordinate rectangle in the external fixture
   artifact covered by `reference_sha256`. Keep the strict `controlqa_floating`
   argument schema as shown above. Complete the helper's non-launch probe first.
2. Start ordinary fresh physical instrumentation with the existing whole
   `ime-smoke` or `perf-active`/`perf-record` selection, verified artifact arguments,
   and `controlqa_floating`. Add geometry only for performance. Record all output.
3. Use the prebound rectangle. For origin `(L,T)`,
   the rectangle is `(L,T,L+1220,T+selectedHeight)`; never substitute scaled
   physical/mini coordinates. Observe **`physical_float_launch_armed`** for this
   exact run, then submit exactly one helper launch using the same nonce:

   ```sh
   env -u LD_LIBRARY_PATH -u LD_PRELOAD CLASSPATH="$QA_DEVICE_JAR" \
     /system/bin/app_process /system/bin ControlFloatingLaunch launch \
     "$QA_NONCE" "$QA_LEFT" "$QA_TOP" "$QA_RIGHT" "$QA_BOTTOM"
   ```

   The helper fixes the QA component, user/display 0, mode 5 and flags
   `0x18000000` (NEW_TASK|MULTIPLE_TASK), passing launch bounds in ActivityOptions.
   It does not verify rotation/density/profile pairing or focus: external
   preflight and the runner's exact guards retain those checks. Save the helper's
   stdout/stderr, exit code and `start_result`; positively identify the new task.
   Do not launch before arming, launch twice, retry after failure, or leave a
   delayed launch pending. Recheck actual initial placement, scale and fit for the
   instrumented route; the manual result is not an instrumented pass.
4. The runner withholds the app window before real `onCreate`, checks physical
   display, focusability flags and **the one selected tuple**, delivers app
   `onCreate` exactly once, reasserts withholding, then checks the same geometry
   and the now-initialized public multi-window/not-PiP flags. It attaches the recorder, emits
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

Legacy `am start-activity --display 0 --windowingMode 5 -f 0x18000000` requests
freeform but exposes no launch-bounds argument on the inspected device. Prior bare
mode-5 geometry was unusable for this contract (375x934px). Keep that evidence;
the bare command is unqualified for the required usable geometry and is neither
the preferred route nor a fallback when the explicit-bounds launch fails.

## Precise remaining limits

The original physical-v6 IME attempt failed before reveal; preserve its 18,927-byte
raw transcript SHA-256 `f33cbb6af5d4193919df81d06960348522e79118c1a16f4c924111a9c179e92b`.
It did not record actual geometry, so the historical bounds cannot be inferred.
A source-backed harness defect is sufficient to reject an otherwise valid launch:
[Instrumentation.callActivityOnCreate](https://android.googlesource.com/platform/frameworks/base/+/refs/tags/android-16.0.0_r1/core/java/android/app/Instrumentation.java#1519)
calls `Activity.performCreate`, which initializes cached multi-window/PiP flags
before app `onCreate` and resets client visibility afterward
([Activity source](https://android.googlesource.com/platform/frameworks/base/+/refs/tags/android-16.0.0_r1/core/java/android/app/Activity.java#9142)).
The runner's old pre-super check read those flags too early. The prospective fix
checks them after framework initialization and before reveal; exact geometry,
display and focusability checks remain both before and after creation. A failed
pre-check remains failed even if post-create observations match.

`physical_float_window_observed` now records pre/post-create stage, task, bounds,
pixel dimensions, configuration density/dp dimensions, display/rotation, window
flags, multi-window and PiP values, including after a failed pre-check when app
creation returns normally. The first rejection is retained in final results and
in `physical_float_validation_failed`; its exception includes observed values.
There is no public numeric windowing-mode getter used here; external mode-5 proof
is still required. [WindowMetricsController](https://android.googlesource.com/platform/frameworks/base/+/refs/tags/android-16.0.0_r1/core/java/android/window/WindowMetricsController.java#81)
reads bounds/density from the associated context configuration, independently of
the cached Activity mode flags. Those metrics are configuration evidence, not
presentation proof; the new receipts must establish actual OEM pre/post values.
The unchanged 11-method non-UI suite adds staged-mode and failed-pre-check
regressions. This revised Java has not been compiled or run by this worker.

`Activity.setVisible(false)` withholds the app's main window, not necessarily the
system/OEM starting preview. The instrumented helper route still requires actual
first-window/preview verification; public `isInMultiWindowMode()` alone cannot
establish freeform rather than split-screen. `am task resize` being listed in help
does not qualify a previsibility correction path. **No resize loop is implemented.** An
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

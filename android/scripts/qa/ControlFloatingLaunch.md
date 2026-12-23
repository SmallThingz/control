# Explicit-bounds QA floating launcher

`ControlFloatingLaunch.java` is an exact copy of root's manually qualified v2
helper source, with no behavior changes. It is a standalone root-operated fixture,
not an app dependency or a public-SDK-only launcher. It targets only
`app.smallthingz.control.uiqa.cloud/dev.aicore.app.phone.PhoneActivity`, user 0,
display 0, mode 5, with `NEW_TASK|MULTIPLE_TASK` and an explicit nonce. It neither
resizes nor selects an existing task, retries, sends input, or performs cleanup.

## Immutable bindings and observed scope

| Artifact | SHA-256 |
| --- | --- |
| This Java source | `c1efaef052212668de4ddba8e752a08dc978a0b22e40f554545fb492a9b14ef6` |
| Qualified `control-floating-launch-v2.jar` (4368 bytes) | `3a9b37d638a264ad6885de085af092ab3d44b8a0e8ed72ad1729aa64224a98a7` |
| Root's downloaded `ActivityManagerShellCommand.java` | `7389671a0e1bfc9549b6628e7ead632d679c105bcfeb43b6c2d945214edfdacf` |

The existing source/JAR/reference source are in root's `.tmp/floating-api-review/`;
no binary is copied into this commit. Preserve the qualified JAR and its receipt.

On 2026-11-24 root reported a successful non-launch probe and then a single manual
normal-QA launch: start result 0, a new task with root/shell provenance, flags
`0x18000000`, freeform mode, initial logical bounds `[0,250,1220,2202]`, 464 dpi,
rotation 0, approximately 421x673dp. Root visually verified readable content
without clipping; InputDispatcher reported physical bounds `[0,250,854,1616]`,
scale 0.7, a normal focusable window, and hidden IME. No resize/correction or input
preceded that observation. These are historical observations, not future origin,
scale, task-ID, PID, or focus guarantees. Root continued manual QA afterward;
cleanup is not established by this first-layout receipt.

This qualifies the tested manual portrait first-layout route only. It does not
establish landscape fit, a v6 instrumented launch, functional input, startup
timing, or performance acceptance. The v6 11-test non-UI pass is separate evidence.

## Build and stage (root operator only)

The following host recipe is provided for a future rebuild; it was not executed
for this documentation/source-copy commit. Use the approved JDK and installed
Android toolchain; record their paths, versions, inputs, output hash and size.
Set `QA_ANDROID_JAR` to the chosen SDK's `android.jar` and `QA_D8` to its matching
build-tools `d8`. The recipe targets the Android 16 qualification device (API 36);
it makes no earlier-device compatibility claim. Run from the repository root:

```sh
set -eu
: "${QA_ANDROID_JAR:?set the approved android.jar path}"
: "${QA_D8:?set the approved d8 path}"
printf '%s  %s\n' c1efaef052212668de4ddba8e752a08dc978a0b22e40f554545fb492a9b14ef6 scripts/qa/ControlFloatingLaunch.java | sha256sum -c -
mkdir -p .tmp
QA_LAUNCH_BUILD=$(mktemp -d "$PWD/.tmp/floating-launch-build.XXXXXX")
mkdir "$QA_LAUNCH_BUILD/classes" "$QA_LAUNCH_BUILD/dex"
javac --release 17 -classpath "$QA_ANDROID_JAR" -d "$QA_LAUNCH_BUILD/classes" scripts/qa/ControlFloatingLaunch.java
"$QA_D8" --min-api 36 --lib "$QA_ANDROID_JAR" --output "$QA_LAUNCH_BUILD/dex" "$QA_LAUNCH_BUILD/classes/ControlFloatingLaunch.class"
jar --create --file "$QA_LAUNCH_BUILD/control-floating-launch.jar" -C "$QA_LAUNCH_BUILD/dex" classes.dex
sha256sum "$QA_LAUNCH_BUILD/control-floating-launch.jar"
wc -c < "$QA_LAUNCH_BUILD/control-floating-launch.jar"
```

A rebuild is not assumed byte-identical to the qualified JAR: compiler/D8 output
and ZIP metadata may differ. Bind its actual digest and probe it before use;
retain the old receipt rather than relabeling the new artifact as already tested.
Root stages the selected JAR through the existing approved transfer mechanism to
an owned device directory, verifies SHA-256 and size there, and makes the file
read-only. No APK install, production-app modification, or device setting change
is required by this helper. Do not remove another run's files or tasks.

## Probe, then one launch

The six arguments are `probe|launch nonce left top right bottom`. The nonce must
be fresh 32-character lowercase hex, except that an instrumented run must use its
already-bound nonce. Width must be 1220 and height 1952 or 1830; coordinates are
nonnegative screen-space rectangle edges, not width/height or scaled mini-window
coordinates. Root must separately bind the selected height to rotation 0 or 3,
density 464 and the current display/reference. The helper does not check those
relationships, display containment, obstruction, focus, or selected IME.

Set `QA_DEVICE_JAR` to the verified device file; `QA_NONCE` to the bound nonce;
and `QA_LEFT`, `QA_TOP`, `QA_RIGHT`, `QA_BOTTOM` to the current approved rectangle.
The following command shapes run in root's device shell with `env -u` available;
an existing Python operator can equivalently remove both variables from the
child environment, set `CLASSPATH`, and invoke the same argv directly:

```sh
env -u LD_LIBRARY_PATH -u LD_PRELOAD CLASSPATH="$QA_DEVICE_JAR" \
  /system/bin/app_process /system/bin ControlFloatingLaunch probe \
  "$QA_NONCE" "$QA_LEFT" "$QA_TOP" "$QA_RIGHT" "$QA_BOTTOM"
```

Probe requires UID 0, constructs options, resolves the exact Binder/hidden methods,
and emits `launched:false`. It does not call the activity-start method, prove
launch authorization, or exercise OEM sizing. It resolves `collectExtraIntentKeys`;
that method is invoked on the Intent only in launch mode.

For manual qualification, first reconcile existing QA tasks, app data/service
state, current activity/focus/IME and other windows under root's authorized scope.
For instrumentation, follow [the v6 sequence](https://github.com/SmallThingz/control/blob/104ec7f8dc2fc20f29a07e51f58d18268c2f0b54/docs/qa/20261124-control-app/performance/FLOATING_RUNNER.md):
wait for the current run's `physical_float_launch_armed` before the single launch.

```sh
env -u LD_LIBRARY_PATH -u LD_PRELOAD CLASSPATH="$QA_DEVICE_JAR" \
  /system/bin/app_process /system/bin ControlFloatingLaunch launch \
  "$QA_NONCE" "$QA_LEFT" "$QA_TOP" "$QA_RIGHT" "$QA_BOTTOM"
```

Save argv, artifact hashes, per-run reference, stdout/stderr, exit code and start
result. A normal process exit alone is not success: inspect `start_result` and
positively identify the new task/component/nonce/flags/provenance against the
before-task inventory. Independently verify AM/WM/Input configuration and actual
visual fit before input. Preserve failures; do not queue a second launch, adopt
an existing task, or silently correct/retry. A manual resize can establish a
different final-fit observation, not first-layout success or v6 admission.
Cleanup uses only positively owned task identity; instrumented QA task cleanup
remains the runner's responsibility, with root verifying its final receipts.

## Source basis and limits

- [Public `setLaunchBounds(Rect)`](https://developer.android.com/reference/android/app/ActivityOptions#setLaunchBounds(android.graphics.Rect)) takes screen-coordinate pixels and is conditional on windowing support. It does not expose OEM scale.
- [Android 16 shell launch implementation](https://android.googlesource.com/platform/frameworks/base/+/refs/tags/android-16.0.0_r1/services/core/java/com/android/server/am/ActivityManagerShellCommand.java#810) constructs display/mode options, collects Intent extra keys, and passes `options.toBundle()` to `startActivityAsUserWithFeature`.
- [ActivityOptions mode setter](https://android.googlesource.com/platform/frameworks/base/+/refs/tags/android-16.0.0_r1/core/java/android/app/ActivityOptions.java#1858) is hidden/TestApi. The helper also reflects hidden manager/Binder APIs; availability must be probed on the actual build.
- [AOSP calling-package check](https://android.googlesource.com/platform/frameworks/base/+/refs/tags/android-16.0.0_r1/services/core/java/com/android/server/wm/ActivityTaskManagerService.java#2349) exempts UID 0 from package/UID matching. This is source context, not a substitute for actual OEM authorization/launch evidence.

No fallback to fullscreen, task reuse, global rotation changes, hidden-API
exemption changes, or app-appearance changes is part of this route.

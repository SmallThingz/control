# Historical CM private-display probe

This preserves the disposable harness used with Kotlin UI
`8d4b1908494a0c8b950ba108cedfada3a26aed90`. It is archived source, outside
Control's build. Only trailing blank-line whitespace was normalized. It is not
an approved device-test launcher.

The single probe passed on CM amethyst/Android 16: a 320×720 owned window
rendered, PixelCopy returned its magenta surface, and one local `performClick`
changed Before to After. The runner reported its display released. Primary
app/window and IME-client identity were unchanged, but `mInputShown` changed
from false to true during the interval. Cause is unresolved. Do not infer
keyboard isolation or rerun the wrapper batch until that gap is investigated.
No wrapper, real-IME, TalkBack or hover runtime acceptance is established.

The probe uses a separate `smallthingz.ui.cloudqa` app/target, temporary
trusted-display permission, private own-focus/no-primary-focus-steal flags,
exact Activity/test allowlists and no global input injection. Flags alone do
not prove runtime isolation. The Activity receives its IME-excluding flags
after launch; admission-time window/IME behavior remains a diagnostic concern.

For build reproduction only, copy this directory's `src/` to
`/workspace/control/.tmp/qa-runner/src/` (the exact path used by the archived
init script), then run from the matching Kotlin UI checkout with the toolchain
variables in the [handoff](../../CONTROL_CLOUD_RESUME_20261124.md):

```sh
./gradlew --no-daemon --max-workers=2 \
  -I /workspace/control/docs/qa/20261124-cloud-probe/isolated.init.gradle \
  :assembleDebugAndroidTest
```

Any future device attempt needs fresh CM skill/ownership checks and a scoped
claim, verified APK identity, an absent or verified owned QA package, before/
after primary focus and IME metadata, an external timeout, and cleanup limited
to this owned package/display. The historical run used `timeout -k 5 45` and
then force-stopped only `smallthingz.ui.cloudqa`. Never substitute the live
Control package. The exact probe's raw receipt, image and APK remain under
`/workspace/control/.tmp/8d4b190-evidence/`; APKs and device artifacts are not
committed. The QA package and both task-uploaded APKs were removed after
collecting evidence; no owned display remained. The lease had lapsed by the
final release attempt; this task holds no active claim.

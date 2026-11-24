# Preserved-window recreation and explicit post-onboarding rerun

This change is a runner/admission fix, with JVM regression coverage. Root owns
the rebuilt test APK, shared ABI check, physical-device execution and cleanup
evidence. Host checks do not prove OEM window routing or a successful app flow.

## Failure retained

The private `normal` run recorded in
`.tmp/control-a39-candidate/normal-tests.txt` used app SHA-256
`c7aa1a42b91d02de4afd03102fd1d372ce3ec65ee429cdf8dcb1a5cf8a30b1bc` and test SHA-256
`2db3668a52b7ea579f24dd5bda2989f8134968cf1a7eab63bfb773c83a3584bc`.
It reached onboarding completion, Undo and Back/discard checkpoints, then
crashed at recreation because the runner rejected the already-attached decor.
It did **not** pass recreation, preference persistence or the whole batch.
There is no runner cleanup receipt. Root subsequently reported no QA Activity
and no display 264; that system cleanup observation does not manufacture a
missing runner cleanup result. Keep the original failed result intact.

## Admission rule

Android 16's [ActivityThread](https://android.googlesource.com/platform/frameworks/base/+/refs/heads/android16-release/core/java/android/app/ActivityThread.java)
can retain the decor/root during `Activity.recreate()`. The replacement
[PhoneWindow](https://android.googlesource.com/platform/frameworks/base/+/refs/heads/android16-release/core/java/com/android/internal/policy/PhoneWindow.java)
is a new Java wrapper using that decor and the previous application token; its
attribute object is new. [Activity.onWindowAttributesChanged](https://android.googlesource.com/platform/frameworks/base/+/refs/heads/android16-release/core/java/android/app/Activity.java)
does not submit that wrapper's attributes until its Activity decor is installed.
ActivityThread updates the retained root after resume instead of another addView.
The runner uses public observations only, with no reflection into these fields.

The original unattached path still requires policy preparation before create,
resume verification before first attachment, and isolated submitted parameters
at first attachment. An attached decor is accepted only if all of these hold:

- It has a fully admitted prior record and completed configuration-change
  destruction, with `isDestroyed=true`, `isChangingConfigurations=true`, and
  `isFinishing=false`. Normal finish and incomplete admission cannot transfer.
- The decor, parent/root, window token and application token match by Java
  reference identity; task and display IDs match too. The held private display
  is independently checked for both the Activity and decor at each observation.
- The new Activity and Window wrapper differ from the old identities. The
  wrapper's attribute object cannot alias the submitted decor parameters.
- Existing submitted parameters already retain `ALT_FOCUSABLE_IM`, ordinary
  window focus and the always-hidden IME state. Unsafe IME isolation flags are
  rejected before any initialization.

The one-use transfer permits initialization of the **new wrapper** before its
`onCreate`, preserving its adjustment bits and carrying forward submitted
`FLAG_SECURE`. Submitted root flags and soft-input mode must remain exactly
unchanged across that preparation. This never repairs an unsafe live root.
After preparation, `FLAG_SECURE` follows the app's privacy policy: for example,
`PhoneActivity.updateWindowProtection()` legitimately clears it when Undo empties
the credential fields. It is not a lifetime IME admission requirement. Actual-app
privacy assertions must independently check when sensitive content needs that
flag; this state machine does not certify those decisions. Wrapper IME policy
and submitted identity/IME flags are rechecked after create, before
and after resume, and during later admission checks. Any observed detach
invalidates transfer and readiness; a different or reattached root needs fresh
pre-attachment evidence. Old records cannot authorize a second transfer.

The decor keeps one listener whose current owner changes on a valid transfer.
No second first-attach event is fabricated. Receipts distinguish
`preserved_window_retired_for_recreation`,
`preserved_window_inherited_before_onCreate`,
`preserved_window_verified_after_onCreate`, and
`preserved_window_verified_resume`. They record `owned_window_generation`, the
original `owned_first_attachment_uptime_ms`, and `owned_inherited_uptime_ms`.
A replacement becomes ready only after its own preparation and resume checks.

These checkpoints do not continuously observe every system-server window
transaction. Root must retain external primary-focus/IME isolation observations
and confirm the normal recreation assertion and final owned-display cleanup.

## Lightweight host regression

From the repository root, using the installed SDK/JDK (no Gradle or device):

```sh
mkdir -p .tmp/control-window-admission-host
/workspace/android-toolchain/jdk/bin/javac --release 17 \
  -cp /workspace/android-toolchain/sdk/platforms/android-37.0/android.jar \
  -d .tmp/control-window-admission-host \
  app/src/androidTest/java/dev/aicore/app/phone/qa/AdmissionRecord.java \
  docs/qa/20261124-control-app/tests/AdmissionRecordTest.java
/workspace/android-toolchain/jdk/bin/java \
  -cp .tmp/control-window-admission-host \
  dev.aicore.app.phone.qa.AdmissionRecordTest
```

The test runs without Android classes on the runtime classpath; only inlined
framework constants are used. Its eight scenarios cover original admission,
repeated preservation with distinct lifecycle evidence, one-use transfer,
unowned/incomplete/finished windows, identity substitutions (including objects
whose `equals()` returns true), unsafe IME flags, detach invalidation and rejection
of submitted-parameter mutations (including security) during preparation. The
security regression covers a secure draft at recreation, legitimate later app
clearing, subsequent resume/recreation, and continued rejection of broken IME
isolation. This is state-machine evidence, not simulated Android execution.

## Explicit resume selection; preserve QA data

Onboarding is now complete in the failed run's QA fixture. The original `normal`
class still explicitly requires onboarding; rerunning it unchanged against this
fixture would fail its entry precondition. Do not reset QA data just to resume
the pending checks, and do not change the original test to silently skip steps.

The separate whole class `dev.aicore.app.phone.qa.ControlNormalAppResumeTest`
uses mode `normal-resume`, the existing `control-normal-app-v1` contract and the
same eight arguments. The coordinated exact allowlist clause in
`ControlQaContract` is:

```java
("normal-resume".equals(mode) && (PREFIX + "ControlNormalAppResumeTest").equals(selection))
```

Root must build the **private** runner test APK containing this class and that
exact selection; the physical-runner artifact cannot run it. Follow the
[README](README.md) signing, actual-manifest, package/hash and ABI checks with
the updated test APK. Preserve the existing QA app/data and recheck its existing
notification admission. The new class requires Home (onboarding complete), the
loaded empty ChatGPT fields, Apply disabled and request notifications preference
false. Overlay preference is read as the value to restore. A mismatched fixture
fails explicitly; no reset, onboarding branch, provider change, credential Apply
or preference repair is performed to force entry.

```sh
am instrument -w -r \
  -e class dev.aicore.app.phone.qa.ControlNormalAppResumeTest \
  -e controlqa_mode normal-resume \
  -e controlqa_contract control-normal-app-v1 \
  -e controlqa_app_sha256 "$qa_app_sha256" \
  -e controlqa_test_sha256 "$qa_test_sha256" \
  -e controlqa_source_revision "$qa_source_commit" \
  -e controlqa_library_revision "$qa_library_commit" \
  -e disableAnalytics true \
  app.smallthingz.control.uiqa.cloud.test/dev.aicore.app.phone.qa.ControlPrivateDisplayRunner
```

Require `normal_resume_preconditions_verified`,
`normal_recreation_retained_draft`,
`normal_preferences_persisted_across_activity_relaunch`, and
`normal_resume_batch_completed`, plus JUnit `OK (1 test)`, owned-display cleanup
and the external isolation observations. The pending assertions are shared with
the original normal class. Preference restoration remains ordinary UI Apply.
The resume result covers only those pending checks on its own APK revision; it
does not turn the earlier crashed run into a pass or claim an identical-revision
full normal batch. An interrupted preference-persistence run can leave a
different explicit fixture; do not silently relax these entry conditions.

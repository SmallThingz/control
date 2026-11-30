# Control cloud resumption — 24 November 2026

This is a historical resumption checkpoint. Current source, actual phone results,
remaining failures and ongoing parallel work are recorded in
[production qualification](CONTROL_PRODUCTION_QUALIFICATION_20261124.md).
The current product freeze is `e4c20fb` with library `e17bec6`; production
readiness remains unaccepted while runtime and performance work continues.

This handoff continues [the published checkpoint](CONTROL_HANDOFF_20261124.md).
The user authorized source work in this cloud environment, CM device QA, QA APK
transfers and live app updates. Control carries the CM connection, so an update
of the live package needs a verified recovery route. No live update is implied
by a source or test result.

## Checkouts and source

- Control: `/workspace/control`, `codex/resume-control-ui`, based on published
  `f84da2f3a432728ebb53bb46bb119f8fff24e973`.
- Kotlin UI: `/workspace/kotlin-ui`, `codex/resume-control-semantic`, based on
  published `9088fbafbbfef8c13b5800de07294ab1bb056b04`.
- `c70836f` cherry-picks `daf0274`: Settings keyboard-focus API.
- `d61db79` cherry-picks `4cf1c16`: lossless credential field proposal.
- `2847193` makes the hover fixture require its close action before accessing
  the visual view. Missing controls fail explicitly rather than being skipped.
- `ca320e1` moves Copy/Regenerate and Show/Hide into shared trailing slots;
  `e56b284` adds selector Help and the whole-selector disabled reason.
  This candidate passed compilation but review found input-admission gaps;
  it must not be adopted as the final candidate.
- `e362ea31f010c6469ddc68b94ffe7740ad7e4d77` addresses all three admission
  findings and adds focused regression coverage.
- `8d4b1908494a0c8b950ba108cedfada3a26aed90` additionally rechecks Help's
  retained owner after either admission callback mutates its state. This is
  the current proposal, pushed to `origin/codex/resume-control-semantic`.
- Control's published dependency pin remains `2ad480784da8e6a7724d1081d09b28a095fd9783`.
  The lint ownership baseline remains empty.

## Verified baseline

The immutable build snapshot in `.tmp/library-baseline` is source-equivalent
to library commit `2847193` (the two cherry-picks plus the nullable fixture fix).

- `:testDebugUnitTest`: 89 suites, 539 tests, zero failures/errors/skips.
- `:compileDebugAndroidTestKotlin`: passed; the checkpoint's nullable-receiver
  compilation blocker is resolved.
- `:assembleDebugAndroidTest`: passed. This establishes APK assembly, not UI
  execution or visual acceptance.
- Build log: `.tmp/library-baseline-jdk-build.log`, Gradle exit 0.
- Control Python checks: `python3 -m unittest discover -s scripts -p 'test_*.py'`
  — 27 passed.
- Control browser checks: `node --test scripts/test-browser-controls.mjs`
  — passed text, Enter, click, sensitive-window and stale-reference checks.

The initial build failed because the preinstalled Java runtime had no compiler.
A verified Temurin JDK archive is installed under `/workspace/android-toolchain/jdk`;
Google SDK archives were checked against the repository's pinned digests.
The first wrapper download also required the environment's HTTP proxy.
These environment failures are distinct from source failures.

Candidate `e56b2848cc82fe26e436bec08575a96bbf890aed` also passed all 539 JVM
tests, Android test compilation/APK assembly, and debug/release AAR assembly.
Its tracked-source manifest was unchanged across the build. Receipts and the
single-copy JVM XML directory are in `.tmp/e56b284-evidence/`.

Earlier proposal `e362ea3` passed the same checks, including all 539 JVM tests,
canonical Android test APK assembly and debug/release AAR assembly. Source
digests remained unchanged; receipts are in `.tmp/e362ea3-evidence/`.
The disposable isolated-display harness also compiled successfully; its
separate app/target ID is `smallthingz.ui.cloudqa`. Harness compilation is not
device acceptance.

Historical `e362ea3` AAR SHA-256:

- Debug: `f5e47edfece5431e725ec352795b1cc17c66945f862c52bc00bfb7224248f018`.
- Release: `7d32e443aede2aa9e951da8210d1507500d6246a39cc72e9d5002176bba3bd9f`.

The subsequent `8d4b190` canonical build also passed all 539 JVM tests, Android
test compilation/APK and debug/release AAR assembly. Its build log is
`.tmp/library-qualified-build.log`. The revised isolated harness compiled in
`.tmp/library-isolated-probe-build.log`; it permits only the probe or the two
reviewed wrapper test classes, excluding the hover fixture and global-input
tests. Its APK SHA-256 is
`8acb32c3df41d9656d272411b62997aed589a6161a8068955f56ef79548c16d0`.

Current `8d4b190` evidence is collected in `.tmp/8d4b190-evidence/`: the
canonical and isolated build logs, one copy of the 89-suite/539-test JVM XML,
tracked-source manifest, exact artifacts and disposable harness source archive.
Current AAR SHA-256:

- Debug: `14d99a872fe5866397c8d2b736e4b5c352cdb3592246a44ff2f7f2fe51f24428`.
- Release: `138ed920cc2f69581a111611b0250d53058b89f43680874a2cb5c9c61c70f196`.

Reproduction in the cloud checkout:

```sh
export JAVA_HOME=/workspace/android-toolchain/jdk
export ANDROID_HOME=/workspace/android-toolchain/sdk
export GRADLE_OPTS='-Dhttps.proxyHost=proxy -Dhttps.proxyPort=8080 -Dhttp.proxyHost=proxy -Dhttp.proxyPort=8080 -Djavax.net.ssl.trustStore=/etc/ssl/certs/java/cacerts'
cd /workspace/kotlin-ui
./gradlew --no-daemon --max-workers=2 \
  :testDebugUnitTest :compileDebugAndroidTestKotlin :assembleDebugAndroidTest
```

## Review and coordination

The [review-council skill](/data/user/0/app.smallthingz.control/files/skills/review-council/SKILL.md)
was read from CM and used for owner coordination and delegated review.
Three inherited-model seats were
used for this bounded implementation/review round: credentials, selector, and
integration/lifecycle review. This is not the usual nine-model council or a
whole-task stop ballot. The implementation seats also cross-review each other's
work. No claim of unanimous task acceptance is made.

Independent review found three concrete issues in `e56b284`: credential actions
did not check ancestor input admission or window focus; selector Help did not
check ancestor admission; and late credential-editor mutations could still
emit callbacks after hiding/detaching the group or closing its ancestor gate.
These are fixed in `e362ea3`, with regression coverage. A window
focus check alone is insufficient: pending key input must also be canceled
across focus loss and restoration.

RD `consistent-ui` had no messages after 21245 when resumption began. Message
21534 records this cloud work, its isolated branches, the unchanged Control pin,
and the request for current shared-modal and rich-choice contracts. The owner's
original worktree is untouched. Messages 21536 and 21541 subsequently announced
the owner's source-only checkpoint: Kotlin UI
`draft/anchored-dropdown-20261123=5578c7d41b41d8ee62f24580a88506e172575a1b`,
Reverb `work/ui-consistency-20261124=0e253a928aace5de206f122e24c62653bdb2f6dc`,
and baseline `qa/ui-performance-baseline-20261124=631949cb`.
The Kotlin UI revision was fetched and verified here. It adds motion/retention
and action-sheet veto fixes, not the missing modal contracts. It is not yet
merged into this independently tested proposal. The owner retained contract
21245 and deferred proposal review to their next thread.

The header/About adapter `03c0ff6` matches the new library APIs by source review.
Whole-app adoption is blocked by callers of removed modal APIs:

- `AgentRequestActivity`: no view-only replacement for `NativeRequestContent`.
  A permission Dialog cannot substitute for content in an application overlay.
- `ControlExports` and `PhoneIntegrationApproval`: deleting edge and drag-handle
  arguments changes placement and dismissal behavior. Preserve security flags,
  request identity, consent admission and exactly-once response ownership.
- `PhoneStyle`/transcript: `createReverbActionSheet` provides a shared bottom
  sheet, but not the old trigger-dependent top/bottom policy.
- Browser permissions: the current library's `show()` is centered and has no
  drag handle. App-local recipe overrides are still migration findings.

Do not merge a pin-only update or suppress these findings in the lint baseline.
The owner now published source fixes and tests for busy nested-fling veto in
`5578c7d`; their exact runtime behavior has not been qualified by this branch.

## Phone evidence and remaining work

CM is connected to amethyst, Android 16. The phone-side canonical source is
still `f84da2f`; its intentional untracked `.worktree/` directory is untouched.
Observed separate QA packages: `app.smallthingz.control.uiqa.next`,
`app.smallthingz.control.uiqa.rd`, and
`app.smallthingz.control.uiqa.rd.settingsdelta`. Package presence does not prove
their source, signer or suitability for a new APK.

The exact `8d4b190` isolated APK was transferred and SHA-256 verified, then
installed as a new disposable `smallthingz.ui.cloudqa` package, UID 10703.
No installed Control/QA package was replaced. Scoped phone claim acquisition
followed current ownership checks and coordination message 21543.

One `CloudDisplayProbeTest` ran under a 45-second external timeout:

- `OK (1 test)`, 1.11 seconds, instrumentation code -1, process exit 0.
- Owned display 234, flags 6276, one owned Activity; runner explicitly reported
  `owned_display_released=true`, corroborated by display metadata afterward.
- The 320×720 owned-window PixelCopy image shows the synthetic magenta surface
  and Before button; the subsequent local click asserted After. PNG SHA-256:
  `66b836c4a3014be14b28c3a5a9c16d947ca33c890be9749fc047301ee1dc0f4b`.
- Primary app/window and IME-client identity remained the same, but
  `mInputShown` changed false → true. A later read returned false again.
  The interval does not establish whether this came from concurrent user
  activity or the fixture. Keyboard isolation is **not qualified**.
- Therefore the two-wrapper/14-test device batch was not run. No credential,
  selector, real-IME, TalkBack, hover or Reverb visual-parity runtime pass is
  claimed. The owned QA process was stopped after the probe.

Raw receipt and image are in `.tmp/8d4b190-evidence/`. Disposable fixture
source is preserved in [the probe archive](https://github.com/SmallThingz/control/blob/104ec7f8dc2fc20f29a07e51f58d18268c2f0b54/docs/qa/20261124-cloud-probe/README.md).
Cleanup completed with exit 0: the disposable package was uninstalled, both
task-uploaded APKs removed, and no owned display remained. The final claim
release reported an absent/expired/other-owner lease; this task holds no active
claim. Coordination message 21549 was corrected by 21550 to reflect this.
All opened CM process streams were drained to closed empty pages, and CM still
reported connected afterward. No live Control update or primary-display input
was performed.
Its late application of IME-excluding flags is a diagnostic concern; do not
repeat the batch from the compile result alone. Use CM's ui-testing and
floating-windows skills and fresh ownership/focus checks. Do not replay the
old uncertain receipt from the original handoff.

Next work, in order:

1. Review/reconcile owner `5578c7d` with this proposal and rerun the canonical
   checks against the resulting exact revision; obtain owner acceptance.
2. Diagnose primary keyboard isolation before running the wrapper batch.
   Preserve the passing render/action evidence and the unresolved IME result.
3. Obtain missing shared-modal/rich-choice contracts and implement Control's
   adapters without deleting placement, consent, focus or lifecycle behavior.
4. Build and qualify the exact resulting Control QA APK on CM, including
   Reverb parity, keyboard/TalkBack, RTL/font sizing and application flows.

Full UI migration and production readiness remain open. Main branches, the
Control dependency pin, installed live Control data and signer are unchanged.

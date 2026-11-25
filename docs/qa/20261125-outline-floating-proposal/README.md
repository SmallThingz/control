# Outline mounted-test floating admission proposal

**Proposal only; no runnable packet or new test-source commit.** Root chooses the
protocol before implementation. Library40b5aaf and its five mounted methods remain
unchanged, **COMPILED, NOT RUN**. No device call, build, install, source import,
global setting change or repeated host suite was performed for this review.

## Concrete source findings

| Finding | Evidence |
| --- | --- |
| Bare launch has no floating contract | `NativeButtonOutlineLayoutIntegrationTest.withButton`, lines279–283, calls ordinary `startActivitySync` with NEW_TASK and no options |
| Five methods create eight Activities | Four methods call withButton once; privateFontAndRtlContexts loops two font scales times two directions |
| Host Activity is private | Source manifest lines5–6 and actual sealed e055 merged manifest both declare NativeMenuAccessibilityTestActivity exported=false; its class is a plain Activity |
| Existing runner is not a drop-in | ControlPhysicalRunner requires Control package/PhoneActivity, exact artifact contract and one creation; library fixture is self-targeting and uses AndroidJUnitRunner |
| Version distinction matters | Root Control source inspected is v3/CM geometry; archived runner SHA28a805da is v4/USB1000x1600/421/r0. Neither tuple is a newly qualified native fixture fit |
| Helper identity differs | CM helper SHAc552a648 requires UID0; USB helper SHAc6ed2277 requires UID2000. Both currently target only Control PhoneActivity |
| Existing builder pins standard runner | Pascal's fixture init asserts AndroidJUnitRunner and records self-target app.smallthingz.control.nativeui.tests |

Full path/size/SHA descriptors and the actual e055 manifest-receipt hash join are
in `source-evidence.json`. e055 is historical numeric-fixture evidence, not an
outline-fixture artifact identity.

Public launch bounds alone cannot establish floating: Android documents conditions
under which bounds are ignored. They do not substitute for explicit freeform mode
and observed task/window ownership. [ActivityOptions reference](https://developer.android.com/reference/android/app/ActivityOptions#setLaunchBounds(android.graphics.Rect)).

Keeping exported=false is compatible with the **proposed CM UID0 route** at the
AOSP component-permission layer: ROOT/SYSTEM exemption precedes the unexported
check. Ordinary unrelated shell UID2000 does not have that exemption. This is
source support, not proof of an OEM start or permission result. Do not make the
Activity public or reinterpret the USB helper as root.
[Android16 ActivityManager, lines4848–4887](https://raw.githubusercontent.com/aosp-mirror/platform_frameworks_base/android16-release/core/java/android/app/ActivityManager.java).

## Recommended minimal protocol

Use **one new externally launched floating host per exact five-method run**, with
eight independently constructed and closed button fixtures inside it. This keeps
the reviewed one-creation lifecycle instead of adding eight launch/cleanup cycles.
The plain Activity has no test state to preserve between cases; each case still
gets its own Fixture, FrameLayout and private configuration context. All original
assertions remain. The change in host lifetime must be explicit in later evidence.

1. Add a test-only, exact-selection runner derived from the reviewed physical
   lifecycle primitives. Reject bare AndroidJUnitRunner execution before any UI.
   Bind the eventual actual fixture hash, self-target package/runner, exact five
   methods, fresh nonce, approved CM reference, display and geometry. Preserve
   existing accessibility services, IME and caller state. No phone-wide idle claim.
2. After fresh operator admission and known prior fixture terminal outcomes, the
   runner records initial owned-package tasks, arms once and reports readiness.
   Averroes uses a separately pinned CM-root helper derivative with only the
   exact fixture Activity target changed. Keep explicit display0, mode5,
   NEW_TASK|MULTIPLE_TASK, nonce, user0 and probe/launch separation. A probe does
   not prove the later launch or fit. No launch from ordinary startActivitySync.
3. Reuse hide/pre-create validation/real onCreate/hide/post-create validation/reveal
   ordering, duplicate/late/wrong-nonce rejection, new-task-root ownership and
   poisoned failure state. Require actual task/window/display/mode/geometry,
   fresh focus/IME/overlap guards and operator visual fit before test actions.
   Public window metrics plus multi-window/non-PiP checks remain supplemented by
   exact external AM/WM/Input mode5, ownership, origin and OEM-scale evidence.
   No fullscreen fallback, existing-task adoption, resize, density/rotation repair
   or silent retry. CM gets its own approved tuple; do not copy USB v4 dimensions.
4. withButton obtains the admitted host and checks its identity/focus before each
   case; it replaces only the owned content and closes/removes each fixture.
   Existing density160/font1 or2 configuration contexts stay private to the test.
   Host Activity remains alive until runner-owned cleanup. An unexpected Activity
   creation/recreation or extra window fails the run instead of being adopted.
5. Runner closes/removes only its positively identified new root task, confirms
   destruction and reports cleanup; Averroes verifies endpoint/caller/global
   preservation. Exact five named terminal test pairs, final count and clean
   instrumentation terminal are separate from cleanup/fit acceptance. Retain
   partial streams and unknown outcomes; never replay an uncertain start or stop.

The old15-second creation latch is a source detail, not a mandate to copy a runtime
cap. The prospective implementation must use explicit armed/created/terminal
reconciliation without introducing automatic timeout/relaunch or weakening the
ownership rules. No reusable start command is offered before the protocol and
actual artifact bindings are selected.

An alternative is eight individually admitted floating launches while preserving
the present Activity lifetime. That needs eight nonce/creation/cleanup handshakes
and more operator work; it is not recommended for this narrow geometry regression.

## Build-only implications and next gate

Control's direct753 child pinning40b5aaf may remain a separate frozen app candidate;
this proposal does not authorize its build/publication. A mounted-fixture runner
requires a later **test-only source commit** and new fixture build/audit: genuine
self-target package, preserving same-key replacement, exact custom runner, private
Activity manifest and actual APK/source hashes. The current builder's standard
runner assertion needs a fixture-specific adaptation. Do not reuse the headless
three-method numeric driver for these five mounted methods.

If app and fixture use different source commits, explicitly prove unchanged
production bytes and label both producer identities; do not label a later fixture
as built from40b5aaf unchanged. No new APK hash exists here. Once root chooses the
protocol, report the final test-only commit and source pins before any fixture
build or Averroes device execution. Root does not operate CM.

Proposal sent to root/Averroes as CM topic25522; original gap notice25515. No
implementation has begun and the five mounted methods remain COMPILED, NOT RUN.

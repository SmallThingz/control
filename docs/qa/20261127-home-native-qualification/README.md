# Home native component qualification

The existing Control release was exercised in cloud-only Android native software rendering. No production source, UI colors, library pin, APK, signing or publication changed. This is component qualification, not installed-app acceptance.

- Production app: `73f19a26a73021fbe82a989a889b555634d741b6`; library: `cb8aac89a46c5ae3fe2e76e3e7c376c34f768fb3`.
- Actual release resource APK: `1ebe16ee1eb935122b8e37055998ab3d0aafb0c53fb0cb49e85596b8464feb50`, 35,760,467 bytes. Runtime classpath files were independently hashed before every run; the complete binding list is retained.
- Repository before this evidence: `1fe76ad43be4b16b3709fc26cd9334ef6a0cd355` (later test/docs commits do not change the production artifact identity).

## Actual results

Nine final focused JUnit cases passed, in separate serial runs:

| Run | Cases | Evidence |
|---|---:|---|
| navigation-run-02 | 4 | Eight actual shared Home controls; public framework forward-focus search, DecorView DPAD_CENTER activation, actual About open/public dismissal/focus return, disabled action rejection. Compact 380×297dp light/font1 and dark/font2. |
| focus-run-01 | 2 | All eight controls in each configuration have stable unchanged-focus captures and reversible off/on appearance. All unchanged and return comparisons are pixel-identical; each focus transition changes pixels inside its actually visible region. Full-window captures retained. |
| state-run-03 | 2 | Seven explicit Home presentation snapshots per theme: disabled preparation, enabled Start/ready or load-failure recovery, running Stop and setup/transcript-slot visibility. Controlled callbacks; settled frames. |
| about-run-03 | 1 | Compact dark/font2 About scrolls through the complete source card and label, invokes one keyboard callback returning false, exposes the actual error card/text, and returns focus after public dismissal. Semantic scroll 0→68px; error reveal to123px. |

Root visually inspected the focused About/Settings light windows, focused Root/Start dark windows, settled loading/ready/running states, and actual About source/error captures. The dark icon plate and existing theme colors remain unchanged. No product defect or visibility correction is claimed from this batch.

The Home state fixture does not instantiate PhoneActivity or run its reducer/services. It deliberately labels its transcript substitute, and does not render the real feedback overlay. It verifies shared presentation rebinding, not successful session recovery or an end-to-end error flow. Controller note/Forget controls belong to Settings and are excluded from accepted Home coverage.

Framework `focusSearch`/`requestFocus` is not physical TAB/Shift-TAB delivery. Activation uses actual DecorView key dispatch; dismissal calls the public shared user-dismissal path, not a physical Back/Escape gesture. Robolectric's key injector forwards to root `dispatchKeyEvent`; it does not establish the system ViewRootImpl post-IME navigation fallback. Accessibility nodes and semantic scrolling are exercised without a TalkBack service. No GPU, OEM launcher, physical keyboard, network, or installed-app claim.

## Failed checks preserved

- Navigation01 required a node for clipped Root before revealing it. Navigation02 uses public rectangle reveal first.
- State01 wrongly placed a Settings controller panel on Home and failed on an absent packaged string name. That claim is retracted; original source/contract and failed logs are retained. No string literal was substituted to force a pass.
- State02 assertions passed but immediate animation captures showed stale button colors. State03 uses the established virtual-frame clock and settled window focus; state02 is not accepted visual evidence.
- About01 called windowFocusChanged before attachment settled; About02 set non-touch mode too late. About03 uses the same supported pre-create input mode and attachment settling as the passing Home fixture. These were harness errors, not production defects.

History includes sources, results and logs. Full failed PNG originals remain in the cloud work directory; accepted images are included here. Previous credential run05 exit143, retained earlier checks and 149 lint warnings remain in [the prior credential evidence](../20261127-credential-component-render/) and [QA package evidence](../20261127-current-qa73-pair/); none were erased or rerun here.

## Device observation remains separate

The documented read-only operation `/system/bin/dumpsys activity processes` is available and was accepted. The earlier categorical claim that instrumentation observation is unsupported is withdrawn. The first direct stream lost a prefix; it remains inconclusive. A distinct ordinary file capture completed with exit0, empty stderr and full local SHA equality (602,305 bytes), then its claim was explicitly released.

The complete output has the expected AOSP footer followed by an OEM `mCastPid` field. The retained strict AOSP parser rejects that suffix; the public review records the exact difference and historical collector recognition without stripping it or certifying absence. Raw process data stays private and is not in this repository. No phone UI, install, launch, close, stop, grant, OAuth or authentication action occurred. The only phone writes were the private diagnostic stdout/stderr/exit files.

QA9051's current absence and possible unsaved-state resolution were not established by this query. A null/expired coordination lease is not safe-session evidence. Existing input/install holds remain. Installed main flows, real OAuth consent/connection, and an equivalent live-preview performance baseline remain open; these component results do not close them.

## Reproduction

The four `run-*.py` scripts bind the existing cloud runtime/classpath, verify resource and dependency hashes, require memory/storage headroom, record compile/render argv and terminal results, and write only a new run directory. They require the retained API36 Robolectric native runtime and matching shared JARs listed under `runtime-bindings/`; they are not a self-contained downloaded runtime. Run one JVM at a time. Existing evidence directories are never overwritten.

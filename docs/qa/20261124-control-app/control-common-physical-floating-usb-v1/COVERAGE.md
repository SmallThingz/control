# Build coverage and final-runtime boundaries

This is a read-only source/retained-evidence assessment, not a new test run or
live-device status report. The producer build is exactly observer
`dd3080a48a7a317eb1b7935ba13021ab46a8fe1a`, parent/target app
`e4c20fbc9f47c9e24ac130fb42bb85cf97798ed9`, library
`e17bec64e38a2d4f1758f993dc1199a57b321a1a`. The observer is signed a78a, targeting
unchanged signed f233. Only the physical runner and floating-contract test differ
from e4; the v4 profile is 1000x1600 / 421 dpi / rotation 0 / display 0.

## What this build establishes

- `assembleUiQaAndroidTest` passes; build, capture and signing/audit exits are 0.
  This assembly executes no Android instrumentation tests. JVM, lint and model
  generation were not requested again.
- All 1,646 Control and 924 library source hashes remain unchanged. All 716
  historical protected paths and 19 protected compiled metrics/contract/performance
  classfiles match their originals, including 13 metrics classfiles. Byte equality
  does not prove equal optimized DEX timing or Android/OEM behavior.
- Exact signer, package, runner, target, raw-to-signed payload and R8-map pairing
  are verified. The packet supplies 42 current classfiles, eight retained e4 model
  XMLs and 101 stable model-selected JAR observations without regenerating models.
- The existing e4 qualification retains 636 app and 561 library JVM passes.
  Planck separately retains 11 positive host floating-contract tests plus negative
  controls. Those host results are referenced rather than rerun or counted as ART
  execution of the newly signed observer.

## Separate evidence already available

The [two-app proof](../common-v8-usb-dd3080-proof/README.md), commits `2ad41f4` and
`bc767bd`, accepts offline a78a identity against both f233 and baseline eae. Its
five hidden SDK methods remain unverified. The unavailable original baseline
compiled R8 configuration and initial typed omissions remain explicitly retained;
the accepted combined proof does not establish invocation, reflection or runtime.

The [replacement archive](../e4c20fb-usb-physical-observer-update-01/README.md),
commit `63e4025`, records 2fc8-to-a78a replacement, observer UID11522 retained and
matching target/production endpoint samples. Installation is not test execution
or continuous isolation.

The [private normal-resume run](../e4c20fb-usb-normal-resume-01/README.md) passed one
test with f233 and private observer 2fc8: draft recreation, preference persistence
and restoration. It is not an a78a physical-runner result. The
[USB Home/Settings fit](../e4c20fb-usb-manual-fit/README.md) qualifies the measured
visual tuple; it does not exercise keyboard input or performance. None of these
separate archives is copied into this producer directory.

## Gaps relevant to final runtime qualification

| Area | Boundary the retained producer/linked evidence does not close |
| --- | --- |
| Actual physical observer execution | Requires an exact admitted a78a run with terminal instrumentation output, full phases and cleanup/preservation evidence. Host parser/launcher controls and installation do not supply that result. |
| IME and editing | `ControlPhysicalImeSmokeTest` checks actual editor binding/visibility and then calls the app's `InputConnection` directly for composition, selection, deletion, NEXT and DONE. Its source explicitly emits `physical_real_ime_composition_exercised=false`. Even a passing smoke run cannot establish keyboard-driven composition, keyboard-language/OEM coverage or accessibility. |
| Paired performance | Unchanged metrics classes and offline identity are prerequisites only. The fixed whole-class `ControlPhysicalPerfTest` selection still needs actual candidate/baseline workload and capture evidence: producer completeness/loss, clocks, frame attribution, environment stability and strict acceptance gates. `perf-active` retains 100 navigation, 100 edit and 100 theme cycles but excludes the fixed 600,000 ms idle phase; an active diagnostic does not qualify idle or the full campaign. |
| Product flows and recovery | Bounded private resume and visual fit do not establish authenticated/provider/network workflows, semantic data migration or active-operation/process-death recovery. Root's owned functional and recovery evidence must close those scopes separately. |
| Production release | The built/signed release remains separate from QA runtime evidence and was not deployed by this lane. No whole-product or production-readiness acceptance follows from this archive. |

These are scope limits, not new defects or claims that a concurrent root run
failed. Root alone owns device actions; later actual receipts may close individual
gaps without rewriting this build's source or historical failures. The original
e4 daemon-stage failure remains preserved and its underlying cause unclassified.

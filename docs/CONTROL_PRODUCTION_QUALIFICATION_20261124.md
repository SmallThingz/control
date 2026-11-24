# Control production qualification — active work

The user rejected a handoff-only stopping point and explicitly requested a
working, highly performant, production-ready application. The prior cloud
handoff is historical evidence, not acceptance. This work remains active until
the application and release candidate are qualified and council objections
are resolved. Source work/builds are in the authorized cloud checkouts; CM is
the device target. Only the coordinator operates the phone.

## Current integration

Latest qualification update (the earlier entries below are chronological evidence):


Newest checkpoint:

- Published library `ad9bb92` now passes 557 JVM tests and all **71 actual-device
  assertions**. [Exact ad9 receipts](qa/20261124-cloud-probe/AD9_DEVICE_EVIDENCE.md)
  replace speculation about the previous nine failures with successful reruns.
  All phase sequences and cleanup are complete. The final modal/permission
  intervals have changed primary client/window metadata, so their isolation
  remains unproven. The fixture app/files are removed and its claim released.
- Reducer `18d4256` fixes an empty-comparison reporting gap and passes 32 tests;
  [the review](qa/20261124-cloud-probe/AD9_METADATA_REVIEW.md) keeps original
  evidence and attribution limits intact. Coordination messages `21950` and
  `21966` ask the other QA operator to reconcile handset ownership and overlap.
  Actual Control QA package identification is being added before its captures.
- The integrated minified UI QA app built and passes current-product payload
  inspection and 16 KiB ZIP alignment. All 549 app JVM tests pass. The test APK
  initially failed R8 on two AndroidX compile-time annotations. Adding the full
  annotation library exposed its Java compiler enum dependency; `fb48db8` instead
  applies AndroidX's exact two test-only rules. The corrected aggregate build,
  final lint report, signed audits and actual app flows remain in progress.
- Reverb's device coordination messages show active testing, not cancellation.
  Shared semantic acceptance is still requested in `consistent-ui` message
  `21924`; publication and passing fixtures do not substitute for owner review.

The next bullets are the preceding checkpoint and retain their original status.

- Control `8aa311b` pins published library `ad9bb92` (921 digests). Real-device
  fixes include source-alpha preservation, reentrant transcript ownership,
  lossless long-address binding and corrected attached/focused fixture readiness.
  Immutable ad9 library build and corrected device runs are in progress.
- The prior immutable 4dc library passed 557 JVM tests and its Android test APK
  built. Actual 54-case device qualification produced 45 passes and 9 failures,
  retained in [4dc evidence](qa/20261124-cloud-probe/4DC_DEVICE_EVIDENCE.md).
  All QA artifacts were removed, complete phase sequences preserved and lease
  released. The nine failures are not yet counted as fixed device passes.
- [Actual file-helper results](qa/20261124-native-files/DEVICE_RESULTS.md) now
  include 530 POSIX passes and 524 supported Downloads passes with six explicit
  unsupported symlink skips, clean fixture teardown and raw paired timings.
  Original post-chmod refusals and the metadata diagnostic remain preserved.
- CDP teardown `b914d5e` guarantees listener/callback retirement after shutdown
  failure and removes static Activity retention. App instrumentation `8ae2c92`
  and opt-in configuration `8d0d1d1` target only the separate minified UI QA
  package. Seven QA Java files compile against cached Android APIs; this is not
  an app APK or runtime pass. All 35 release script tests still pass.
- The initial minified build was canceled after its 1.5 GiB Kotlin compiler spent
  over 300 seconds in full GC. A 4 GiB in-process serialized build avoids that observed
  thrashing. The first retry failed during task selection when instrumentation
  changed the test build type; explicit QA opt-in and matching task names now
  preserve normal debug builds. Final compile/lint/R8/audit remain pending.
- [Public connector provenance](qa/20261124-release-artifacts/README.md) records
  exact recovered canonical binaries/notices. Original production signing
  material remains on RD; its public certificate matches the installed signer.
  No private signing material was copied and no live update occurred.

The next older checkpoint below remains historical, not a claim that later
source or device results have already passed.

- Control now delegates main/settings frames, browser panels/chrome, common
  widgets, request presentation, transcript, permission/provider/transfer content,
  window geometry and system-bar policy to shared components. Adapter `f711787`
  pins published library `4dc942632f49fceb5b9fedf0a22066c72b792a66` with 921
  source digests. Owner acceptance remains requested, not inferred from publication.
- Integrated app at `a2a2c7c` / library `ebcf06f` compiles and passes **549 JVM
  tests in 81 suites**, with zero failures, errors or skips. Lint reports three
  errors and 153 warnings, down from the prior 266 errors. All three remaining
  errors concern request-overlay layout construction; shared `4dc9426` and app
  `f711787` move it into the library. The corrected lint/unit and minified UI QA /
  release builds are in progress. The empty lint baseline remains unchanged.
- Native tree `2ddf52758672de6dc3ae087552d7b77dfc29d046` passes 168 host tests
  in nine suites, with no failures or ignored tests. Three Android ARM64 binaries
  build with 16 KiB-aligned load segments. Actual CM paired helper qualification
  passed **530/530** on POSIX storage. Downloads recorded 522 passes, two failures
  affecting both baseline and candidate guarded replacement, six unsupported
  symlink skips, and a fixture cleanup failure. Those remain recorded failures
  while the fixture and filesystem behavior are diagnosed. Full compressed raw
  reports are in `qa/20261124-native-files/device-evidence/`. Helper timings are
  not whole-application performance acceptance.
- All 15 ownership-detector tests and 35 release/signing/payload script tests pass.
  Current-product payload audit and minimum version-code gates are implemented;
  no signed final release has yet passed them.
- Historical library e4 device failures remain in
  [E4 device evidence](qa/20261124-cloud-probe/E4_DEVICE_EVIDENCE.md). Corrected
  immutable `7170223` passed **10/10 sensitive modal and 3/3 permission-focus
  device tests**; full receipts and cleanup are in
  [717 device evidence](qa/20261124-cloud-probe/717_DEVICE_EVIDENCE.md).
  Its 553 JVM tests and Android-test APK build pass. Later credential/selector
  and semantic UI fixture verification is in progress against immutable `4dc9426`.
- Both canonical connector bundles have been recovered and their unchanged full
  packaging hashes verified. OpenAI used verified public build-ID notes; the
  Cloudflare original was recovered from the verified RD public artifact using a
  checked binary delta. Fresh local rebuilds differed, so this is exact artifact
  recovery, not a reproducible-source-build claim. Public notices also match.
  Provenance is in `.tmp/{openai-runtime,cloudflared}-canonical/RECONSTRUCTION.json`.
  No private credentials or live application data were exported for this recovery.
- Shared owner acceptance, clean final lint, signed/minified release qualification,
  normal app device flows, real IME/TalkBack, paired application performance,
  update/recovery and the common-evidence nine-seat ballot remain open. This
  checkpoint is not production acceptance.

- Control branch: `codex/resume-control-ui`; header/About adapter integrated
  as `0e3e8d7` atop documentation checkpoint `7e01e6d`.
- Library branch: `codex/resume-control-semantic`; published merge
  `5f26bbcc7e4ae9ae7babef97c539d496a665e557` integrates owner `5578c7d` with
  proposal `8d4b190`. Canonical checks: 89 suites, 541 JVM tests, no failures,
  errors or skips; Android test Kotlin and debug/release AAR compilation pass.
  Log: `.tmp/library-5f26bbc-build.log`.
- Control's working dependency manifest now pins the published merge with 876
  source digests. This is an integration candidate, not release approval.
- First full-app compilation is diagnostic while integration is in progress.
  Repeat required checks against the final immutable candidate before acceptance.

## Shared ownership

Reverb continuation is active (topic message 21552). Requests 21553 and 21575
ask for concrete shared request-overlay, confirmation/permission modal and
rich-choice contracts. The coordinator proposed wrappers using existing shared
recipes and asked the owner to approve the bottom-sheet/centered-modal policy.
No app-local appearance or silent behavior deletion may substitute for these
contracts. Owner worktrees remain untouched.

## Qualification work

1. Finish semantic settings/browser/modal integration and resolve compilation
   and ownership-lint findings without expanding the empty lint baseline.
2. Exercise normal application entry points on an exact, separately identified
   QA build: onboarding, settings Apply/Undo and credential privacy, browser
   navigation/tabs/history/permissions, requests/integrations, import/export,
   transcript, connection/session and recovery flows.
3. Resolve the private-display keyboard-isolation gap. Preserve earlier probe
   evidence; add admission-time window handling and metadata attribution before
   repeating device input. Include actual keyboard/accessibility behavior in
   final application checks, not just local `performClick` tests.
4. Build the native bridge and both pinned Android tunnel clients; produce the
   exact minified release candidate, run release/security/localization checks,
   and verify package/signer/update/data-preservation behavior. Never bundle
   real credentials or interrupt the live CM transport without recovery.
5. Measure equivalent baseline/candidate production workloads for startup,
   interactive rendering, transcript/transport/file operations and sustained
   resource growth. Record device/build/refresh rate, sample sizes, failures,
   variance and limits. Select numerical budgets from the baseline and actual
   user-facing constraints before calling performance acceptable.
6. Circulate proposals for independent critique; fix concrete findings and run
   decisive checks. Send every council seat the same final revision, evidence
   and remaining limits for whole-task STOP/CONTINUE review. The coordinator
   does not vote, and partial/source-only votes do not establish acceptance.

## Council

Nine distinct perspectives will be recorded. All seats use the inherited
available model, a disclosed substitution for the skill's mixed-model lineup.
Seats convened: credentials/settings (Peirce), browser/selector (Pasteur),
integration/IME lifecycle (Poincare), release/security (Avicenna), performance
(Aquinas), transport/recovery (Halley), processes/files (Linnaeus),
tests/correctness (Locke), and application/accessibility (Kierkegaard).
Original seats are retained for a final common-evidence ballot. There is no
full-council pass or final stop ballot.

No production-readiness claim has been made. Exact remaining failures and
runtime evidence must be updated as work proceeds, not hidden by compilation
success or by the earlier one-test probe.

## Integration evidence added during qualification

- Library `6757450e7b53b88e09f9b1c6e62c30cd5fa168f3` is published on
  `codex/resume-control-semantic`. It includes permission-window focus admission
  (`e90d710`), opt-in test-window IME exclusion (`bee177c`), stable-selector layout
  (`53def27`), Reveal minimum touch targets (`43f2664`), and concrete shared
  confirmation/request-panel proposals. Library and Android-test Kotlin compile
  passed in 52s; log `.tmp/library-modal-diagnostic-2.log`. Device execution of
  the new security and touch regressions is pending. Owner messages 21641/21656
  request semantic presentation approval; publication alone is not approval.
- Control integrates settings recovery/accessibility `be90050`, isolated minified
  UI QA endpoints `7fae012`, and canonical browser permission API `2158f7d`.
  `uiQa` uses 18765/18766 and its own package; production retains 8765/8766.
  Five QA configuration tests pass. Existing guarded privateQa behavior remains.
- Native file staging proposal `73c12fe` passed 19 focused unit and 8 subprocess
  tests. Android filesystem compatibility and the brief complete-file
  link-to-rename crash interval require qualification before acceptance.
- The revised admission probe used immutable library `5f26bbc`, QA UID10704,
  private display239, and APK SHA256
  `3ef4b45a1463430cd5ac1939e444572cf98f078ba6b4808bf217ed156173da87`.
  It reported preparation before onCreate, verified first attachment, a 320x720
  own-window PixelCopy with 13280 magenta samples, one local action, and display
  release: OK (1 test), 1.067s. Own package/APK/helper were removed and streams
  drained. Evidence: `.tmp/qa-admission-evidence/admission-probe-stream.txt`
  and `admission-cleanup.txt`.
  The combined before/probe/after stream exceeded the process retention bound;
  the immediate before snapshot is incomplete. After history shows no new IME
  show/start entry during probe uptime 380399828..380400851, but this is not full
  isolation, keyboard, accessibility or application acceptance. The recorder
  and OEM/AOSP window-name reducer are being corrected before broader testing.
- Locally rebuilt connector binaries differ from packaging pins. The installed
  public connector binaries match the existing pins exactly; only those binaries
  and their public notices are being exported for reproducible packaging. No
  credential assets or live-app data are exported by this operation.

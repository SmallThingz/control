# Control production qualification — active work

The user rejected a handoff-only stopping point and explicitly requested a
working, highly performant, production-ready application. The prior cloud
handoff is historical evidence, not acceptance. This work remains active until
the application and release candidate are qualified and council objections
are resolved. Source work/builds are in the authorized cloud checkouts; CM is
the device target. Only the coordinator operates the phone.

## Current integration

Latest qualification update (the earlier entries below are chronological evidence):

- Control integrates semantic main/settings frames (`cba4e86`), browser panels
  (`5c82263`), common widgets/request presentation (`9b78865`), transcript
  (`24bb710`), and permission/provider/transfer content (`9eabd5a`). Browser chrome
  remains in progress. Library candidates through `7170223` are locally committed;
  publication and the final Control dependency pin are still pending.
- Native tree `2ddf52758672de6dc3ae087552d7b77dfc29d046` passes the full 168-test
  host suite (9 suites, no failures or ignored tests). All three Android ARM64
  bridge/helper binaries build successfully and have 16 KiB-aligned load segments.
  Logs: `.tmp/native-final-host-tests-compact.log`,
  `.tmp/native-android-final-build-retry.log`; hashes and segment evidence:
  `.tmp/native-android-build-evidence.json`. Initial builds exhausted disk; the
  successful reruns use reduced host debug artifacts. Actual phone file-helper
  compatibility/performance tests remain pending.
- All 15 ownership-lint tests pass. This validates the detector changes, not a
  clean current application lint report. The latest app lint remains the prior
  266-error diagnostic until the completed migration is checked again.
- Release audit `85843e3` adds explicit current-product payload qualification and
  a minimum version-code gate. Its 35 script tests pass. No signed release APK
  has yet passed that audit.
- Exact library `e4c3e51` device results and failures are recorded in
  [E4 device evidence](qa/20261124-cloud-probe/E4_DEVICE_EVIDENCE.md): probe 1/1,
  sensitive modal 3/10, permission focus 2/3, credential/selector wrappers 14/17.
  Modal and permission readiness corrections are `d76d8af`; wrapper failures are
  being investigated. No failure has been counted as passing. Own QA package and
  files were removed, receipt streams drained, CM confirmed connected, lease released.
- The integrated library build at `d76d8af` caught an unretained constructor
  density reference in `ReverbControlScreenFrame`; `7170223` fixes it. A corrected
  immutable build and device reruns remain required.
- The OpenAI Android runtime bundle is recovered byte-for-byte at the unchanged
  packaging pin using a verified 136-byte public build-ID delta; see
  `tunnel/README.md` and `.tmp/openai-runtime-canonical/RECONSTRUCTION.json`.
  The Cloudflare rebuild still differs beyond build-ID notes and is unresolved.
  No packaging hash was relaxed. No private credentials or live app data were
  exported for this artifact recovery.
- Shared owner acceptance, the current full-app compile/unit/lint run, minified
  release, normal application device flows, real IME/TalkBack, paired performance,
  update/recovery qualification, and the common-evidence nine-seat ballot remain
  open. This checkpoint is not production acceptance.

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

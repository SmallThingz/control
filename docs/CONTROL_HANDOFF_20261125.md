# Control continuation — 25 November 2026

Work is active. This checkpoint is not production acceptance or a stopping point.
The user requested parallel implementation, readable floating windows, actual
phone QA, and continued work until the application is production ready.

## Source and published branches

- Main coordination/evidence checkout: `/workspace/control`, branch
  `codex/resume-control-ui`.
- Combined candidate: `bd555487b3c746c65006b606fe1dab2ac7197977`, published on
  `codex/final-lifecycle-candidate-20261125`. It includes MCP route retirement and
  binding-death handling, opening-listener recovery, and fewer intermediate
  credential-action allocations. Native bridge and build inputs are unchanged.
- Shared library: `a0e6cc74e6a5b16e4a4717e614d08aadab02ba88`, published on
  `codex/e17-icon-density-guard`; it avoids unchanged-density icon layout requests.
- Reverb coordination and the shared-library contract remain active. Existing
  appearance contracts remain in the shared library.

## Actual evidence at 00:32 UTC

The combined candidate passed 143 JVM tests with no failures, errors or skips.
Its QA build passed, including explicit Android test compilation and lint
(150 warnings). QA and production release builds, signing and audits are now
complete. The 150 warning signatures match e4, with no errors or fatal issues.
QA APK SHA256 is `903efdfcfa1a6ef4c01ab0a161da31dfe3c228f211e714021a72945a17bfe51f`
(34,568,537 bytes). Production release SHA256 is
`fc44e597c9e4c600211bf52f769fb01912ceb5db6823b2b236428db5042fff10`
(34,494,635 bytes). Neither is installed or runtime-qualified. See the
[exact build archive](qa/20261124-control-app/final-lifecycle-bd555-build/README.md).

Commit `4534da1` adds tests without changing native production code. Fresh locked,
offline Cargo compilation and execution passed eight request-enable tests plus
the public HTTP transport test, including three discovery cases and twelve
malformed-result vectors. This closes the earlier host execution gap; it does
not establish Android provider consent or deployed connector behavior.

USB still has F1 `fa370c/a0e6`, signed APK `e0477f38…`, and observer9b. Actual
normal Home and Settings fit passed at 1000×1600, 421dpi, rotation0, display0.
Unused credential editors were empty, Apply disabled, and the prior normal
notification choice preserved. Owned task37203 was closed normally and its
incoming caller restored. No credentials or Start action were used in this check.

The subsequent full workload passed two JUnit tests in 147.738 seconds: 100
navigation, 100 editing/Undo and 100 theme/Undo cycles. All fourteen postchecks
passed. There were no workload/structural issues or recorder losses. Raw stdout
is 4,263,337 bytes, SHA256
`bf3e420eb2ead21b6ef42c378c0a719839e2c7711dd580faccd6c6f79b11f346`.
The unchanged performance gates still fail: p95 frame overruns are 35.184874ms
navigation, 9.90696ms editing and 11.101611ms theme. This is diagnostic evidence,
not a controlled causal speedup or an accepted campaign slot. Slots remain 0/12.

CM still has `e4/e17`. Its operator has launched new QA task8851 and is reconciling
post-launch task/geometry checks before input. Requested wide bounds were
replaced by HyperOS, and the previously protected hidden task8831 was absent
from the post-launch inventory. Preserve the original failure, do not relaunch
or reopen8831, and establish the exact current owned task before normal input.
Actual provider consent flows, connection/revocation and active recovery remain
unfinished; no normal Start or provider credential is claimed by this checkpoint.

## Current ownership and next steps

- Root: USB actions, with fresh shared-phone coordination. USB was released after
  the full F1 workload; other apps have actual turns. No root input is queued.
- Averroes: sole CM operator; Halley supports its normal UI/provider helpers.
  Use the independent `device/cm-amethyst-control-uiqa` coordination topic.
- Pascal: completed exact QA/release build and signing evidence.
- Heisenberg: signed combined candidate/observer06 compatibility proof.
- Boole and Kuhn: bind the exact new artifacts into update and measurement
  packets, then archive actual measurements without rerunning old recordings.
- Linnaeus and Newton: finish public MCP contract tests and deployment evidence.

After exact artifacts are ready, update the QA app and separate observer06, then
measure that combined candidate. Do not describe the difference as an isolated
F1 effect. Complete actual normal provider/consent/revocation and recovery flows,
including the final source revision. The exposed CM connector schema still needs
verification for active/inactive discovery; host tests do not establish external
schema deployment or real Android consent behavior.

Use isolated RD worktrees; never edit the shared tracked RD checkout. Preserve
existing artifacts, evidence, credentials and installed app data. Do not inspect
or signal the protected RD process or use broad process scans. Do not cap tests,
use an emulator, change global display settings, or fall back to fullscreen.
Keep secrets and raw private UI/capture data out of Git. Coordinate only actual
same-phone conflicts; independent phones and host work continue in parallel.

The detailed, continuously updated record is
[production qualification](CONTROL_PRODUCTION_QUALIFICATION_20261124.md).
[Actual F1 fit and cleanup](qa/20261124-control-app/f1-fa370c-usb-normal-fit-01/README.md)
contains the retained parser and hierarchy limitations as well as the successful
normal observations. Preserve those original failures; do not silently rewrite
them into passes.

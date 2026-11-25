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
- The candidate and library pin are also merged into the continuation branch at
  `31cbe7e` and pushed. Later native changes are test-only; the signed artifact
  source remains `bd555487`, not the documentation branch head.
- Shared library: `a0e6cc74e6a5b16e4a4717e614d08aadab02ba88`, published on
  `codex/e17-icon-density-guard`; it avoids unchanged-density icon layout requests.
- Reverb coordination and the shared-library contract remain active. Existing
  appearance contracts remain in the shared library.

## Actual evidence at 00:55 UTC

The combined candidate passed 143 JVM tests with no failures, errors or skips.
Its QA build passed, including explicit Android test compilation and lint
(150 warnings). QA and production release builds, signing and audits are now
complete. The 150 warning signatures match e4, with no errors or fatal issues.
QA APK SHA256 is `903efdfcfa1a6ef4c01ab0a161da31dfe3c228f211e714021a72945a17bfe51f`
(34,568,537 bytes). Production release SHA256 is
`fc44e597c9e4c600211bf52f769fb01912ceb5db6823b2b236428db5042fff10`
(34,494,635 bytes). The QA app is now installed on both phones; the production
release is undeployed and runtime qualification remains open. See the
[exact build archive](qa/20261124-control-app/final-lifecycle-bd555-build/README.md).

Commit `4534da1` adds tests without changing native production code. Fresh locked,
offline Cargo compilation and execution passed eight request-enable tests plus
the public HTTP transport test, including three discovery cases and twelve
malformed-result vectors. This closes the earlier host execution gap; it does
not establish Android provider consent or deployed connector behavior.

USB now has the exact903 QA APK (`bd555487/a0e6`) and observer06. Both normal
same-key replacements completed at 00:47 with verified identities and all declared
endpoint preservation checks passing. Caller Reverb task37175, focus, IME and
production samples were preserved; no QA launch or input was part of the update.
See [the actual dual-update archive](qa/20261124-control-app/bd555-usb-dual-update-01/README.md).
Fresh903 fit and workload are ready for the next coordinated USB gap.

The preceding F1 `fa370c/a0e6`, signed APK `e0477f38…`, and observer9b had actual
normal Home and Settings fit passing at 1000×1600, 421dpi, rotation0, display0.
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

CM task8851 was reconciled and closed normally, with terminal exit0, closed EOF
and preservation checks passing. The original launch failure remains: HyperOS
replaced the requested wide bounds, and previously hidden task8831 was absent.
Do not reopen8831 or turn its old absence into a prerequisite for every new action.
The exact903 QA APK is installed on CM with terminal exit0, closed EOF and all
twelve update-preservation checks passing. Its fresh normal floating launch is
still in progress; no successful new fit is claimed here. Actual
provider consent, connection/revocation and active recovery remain unfinished.
No normal Start or provider credential is claimed here.

Both exact903/observer9b and903/observer06 compatibility proofs are sealed. Each
checks 67 supported references per app with no missing linkage, other gaps or
inverse collisions. Five hidden SDK methods and the historical baseline compiled
configuration remain explicit limits. This is artifact identity, not runtime
acceptance. USB app and observer updates, fresh normal fit, and the combined
workload packets are fully bound and staged. Both USB updates are complete. Gallery
font/rotation restoration and AllDoc caller cleanup are also terminal; the next
fit/workload awaits Reverb's actual short turn and ZFM's background update. Lease
expiry alone does not establish that a phone is available.

## Current ownership and next steps

- Root: USB actions, with fresh shared-phone coordination. USB was released after
  the full F1 workload; other apps have actual turns. No root input is queued.
- Averroes: sole CM operator; Halley supports its normal UI/provider helpers.
  Use the independent `device/cm-amethyst-control-uiqa` coordination topic.
- Pascal: completed exact QA/release build and signing evidence; now implements
  the separate external FrameTimeline report with Planck's normal-input controller.
- Heisenberg: both signed combined-candidate compatibility proofs completed.
- Boole and Kuhn: bind the exact new artifacts into update and measurement
  packets, then archive actual measurements without rerunning old recordings.
- Linnaeus: public MCP tests completed; investigates the exact live connector
  schema deployment path. Newton's lifecycle fixes and fresh fit packet are complete.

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

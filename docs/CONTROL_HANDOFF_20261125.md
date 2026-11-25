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
- The next candidate is `462b65bd6051c9054e83221171ecb40f87e6358c`, directly on
  `bd555487`, published as `codex/provider-marker-candidate-20261125`. It skips
  unused device-storage directory resolution on unlocked provider reads. The
  four-line production change is integrated here as `b3a8189`; focused controls
  passed. QA/release builds, signing and audits passed, including 158 JVM tests
  (143 lifecycle/recovery plus 15 settings-import tests), explicit Android test
  compilation and unchanged 150-warning lint signatures with zero errors.
  QA APK is `c93c1b1cfd0ee3d9125b5f4ea7b2f6dbe96705ef286f8419eab13bd15f46ab22`
  (34,568,537 bytes); undeployed release is
  `126d2c467ba70e5fb23d4b45ef7c94f673e826f28b4ceea1958c675ba08877d4`
  (34,494,635 bytes). Neither phone has this
  new candidate installed, and no measured speedup is claimed.
- CM subsequently exposed stale integration-Apply feedback after normal Undo.
  Fix `7c85e46` is integrated here as `df3575e`. The clean combined candidate is
  `e99027b893339fa7bf0bca0d1e8f4221b2294be9`, direct parent `462b65bd`, published
  on `codex/settings-status-candidate-20261125`. It clears obsolete draft feedback
  while preserving unrelated errors, configuration-only failure feedback and
  provider authorization. Seven focused regression tests and 200 actual combined
  JVM tests passed; QA/release packaging is still running. No phone has this fix.

## Actual evidence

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
Fresh903 Home/Settings/normal-scroll fit passed on owned task37219 at
1000×1600/421dpi/rotation0/display0. Both unused credential editors were empty,
Apply disabled and the prior normal notification choice preserved. Exact-task
closure restored the incoming Reverb caller. See [actual fit](qa/20261125-bd555-observer06-manual-fit-01/README.md).

The subsequent combined903/observer06 workload passed two JUnit tests in
145.711 seconds and all fourteen endpoint checks. It completed 100 navigation,
100 editing/Undo and 100 theme/Undo cycles, 301 snapshots and 2,903 frames,
with no recorder loss or structural/workload issues. Raw stdout is 4,273,470
bytes, SHA256 `81ab83ab2da73c4b4981abc25e456df60c30ddf5c0ce796347c2c7ac7d9b1dfe`.
A single decode and strict analysis still failed all p95 frame-overrun budgets:
34.114171ms navigation, 7.280563ms editing and 5.238484ms theme. Navigation
p99 also fails; editing/theme p99 meet the 16.6667ms limit. This is an unpaired
diagnostic, not an isolated causal improvement or production acceptance.
See [the complete analysis archive](qa/20261124-control-app/bd555-usb-active-lifecycle-diagnostic-01/README.md).
USB was actually idle and caller-restored at 01:03; no root device job remains.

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
twelve update-preservation checks passing. Fresh owned task8866 now has the
observed wider, shorter layout: logical1560×1220 at scale0.7, physical1092×854.
Home fit and normal Settings navigation succeeded. The operator reports the
preference saved in CM persistent memory under `control-user-floating-size`;
the repository reference preserves later user adjustments. Cloudflare was
selected normally. The first credential request returned no HTTP response; a
separate normal proxy request subsequently returned HTTP403, “Your request was
blocked.” Neither produced a credential. There is no retry or bypass, and the
agent-created provider draft was undone normally. Source review rules out the
hidden external-bridge mode for this artifact. The normal Integrations UI shows
plain, missing and long descriptions; genuine provider Deny has returned to
Settings, with Allow and local disable continuing. These local checks do not
establish agent-requested consent, active/inactive MCP calls or active recovery.
Averroes remains the sole CM operator.

Both exact903/observer9b and903/observer06 compatibility proofs are sealed. Each
checks 67 supported references per app with no missing linkage, other gaps or
inverse collisions. Five hidden SDK methods and the historical baseline compiled
configuration remain explicit limits. This is artifact identity, not runtime
acceptance. USB app and observer updates, fresh normal fit, and the combined
workload packets are fully bound and staged. Both USB updates, new manual fit and the full diagnostic are complete.
Root completed a short normal-input trace of the current903 app. Fresh task37273
passed Home/Settings/Home fit, then two ordinary Settings/Back cycles completed
with all four resulting screens visually verified. Per-input guards check the
actual owned window/task/geometry and quiet input state. Full APK hashing stays
outside these four inputs, with 500ms quiet intervals before and after each input;
all trace data, including guard work, is retained. The 4,191,465-byte trace has
SHA256 `21b6e6be204524b98581477cdb994bb39e13776e5e16bfe274bf0bdc46ff44e8`.
Analysis found 48.430/20.943ms of main-thread execution before the initial Settings
frames, versus 2.944/1.735ms runnable delay. Measure/layout was 1.292/0.546ms;
both initial Settings frames missed deadlines, while Back frames reported no
jank. Named slices do not attribute the preceding CPU work to a Java method.
The configuration no-flush/discard flags remain explicit limits. No old failure
is rewritten into a pass. Root is preparing the same ordinary-input comparison
for the built marker-only candidate; no causal speedup is established.

The initial Perfetto query failed because the consumer socket was absent. Actual
metadata then showed `persist.traced.enable=false`, never-started tracing
services and both sockets absent. A coordinated standard temporary enable worked:
the query returned exit0, zero active sessions and the FrameTimeline, frame,
ftrace and process-stats sources. Root stopped tracing services and restored
the exact original `false` property. Volatile init states changed from empty to
`stopped`; that difference is retained. No trace or UI action occurred during
this capability check. See the [original failure](qa/20261124-control-app/usb-external-capability-01/README.md)
and [successful enable/query/restoration](qa/20261124-control-app/usb-external-capability-enable-01/README.md).
The first real capture start then failed before capture because Perfetto could
not read `/data/local/tmp`. Moving the unchanged config to its documented
`/data/misc/perfetto-configs` directory produced a successful source-start
acknowledgment. The original failure remains retained. After the four inputs,
the exact owned capture process was stopped normally, zero sessions remained,
the file readback matched its device hash, and the original tracing property was
restored. Exact-task closure restored the AllDoc caller with all endpoint checks
passing. The expired lease release returned `INVALID_ARGUMENT`; it is not recorded
as a successful release. No Control USB job, UI or restoration debt remains.
Fresh coordination and actual ownership remain necessary for each UI workload;
lease expiry alone does not establish phone availability.

## Current ownership and next steps

- Root: USB actions, with fresh shared-phone coordination. The normal903 trace
  and caller restoration are complete; other apps have actual turns. Candidate
  update/trace preparation is host-only until a genuine shared-phone gap.
- Averroes: sole CM operator, exercising normal Integrations consent and disable.
  Use the independent `device/cm-amethyst-control-uiqa` coordination topic.
- Pascal: completed exact462 QA/release build/signing; now builds exacte99027b
  with the independently reviewed Settings feedback fix.
- Planck: completed903 raw-trace analysis; prepares comparable candidate analysis.
- Newton: prepares exactc93 same-key update and fresh floating-fit packet.
- Halley: independently reviewed the marker patch and implemented/tested the
  actual CM Undo feedback fix; source work complete, runtime verification pending.
- Boole: completed issuer/network and external-bridge reviews; no device actions.

The exact QA app/observer updates and combined-candidate measurement are complete.
Continue the separate normal-input investigation and actual CM provider flows. Do not describe the difference as an isolated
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

Workspace note: the completed old `plugin-discovery-docs-v1` worktree moved to
`/dev/shm/control-plugin-discovery-docs-v1-preserved` after all 2,496 entries
matched before/after. Git metadata was repaired and its old path remains an alias;
no artifacts were discarded. New large temporary outputs stay in RAM or RD.

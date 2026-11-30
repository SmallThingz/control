# Control production qualification — active work

The latest integrated UI source is `f2d8f4b7` with shared UI `5c443299`; its corrected combined build and strengthened signed-pair audit passed. The preceding `a35e859c` producer’s signed `e8f2` QA app **failed physical startup** with an inaccessible Kotlin superclass despite successful compilation, lint, signing and presence-only ABI checks. Root completed owned-task cleanup and restored the original endpoint; no new instrumentation ran. The reviewed packaging/access-check correction and separate active-session recreation fix are integrated, with signed `88e032bb` / `be446846` artifacts verified; bounded USB startup/Home/Settings/Back and owned closure now passed. Broader runtime acceptance remains pending. [Current UI refresh status](CONTROL_UI_REFRESH_20261125.md) supersedes the historical source/device snapshots below. Earlier performance failures remain evidence; the new candidate has only the bounded manual result above, no performance acceptance, and is not production-ready.

The user rejected a handoff-only stopping point and explicitly requested a
working, highly performant, production-ready application. The prior cloud
handoff is historical evidence, not acceptance. This work remains active until
the application and release candidate are qualified. Source work/builds are in the authorized cloud checkouts; CM and
a distinct USB handset are device targets. Since the user’s renewed parallel-work
request at 23:52 UTC, root operates USB and Averroes exclusively operates CM;
Halley supports CM backend/UI source work. Each phone has one active input owner.

## Current integration

The c73/40b5 candidate completed57 app JVM tests, explicit Android compilation, QA/release builds/signing/audits with unchanged150 lint signatures. Main pin8f3a10c and [build evidence](https://github.com/SmallThingz/control/blob/104ec7f8dc2fc20f29a07e51f58d18268c2f0b54/docs/qa/20261125-outline-coherence-build/README.md) d09dfdd are integrated. QA3cb65a69 is installed on CM: [actual wide Home/Settings smoke](https://github.com/SmallThingz/control/blob/104ec7f8dc2fc20f29a07e51f58d18268c2f0b54/docs/qa/20261125-outline-cm-app-01/README.md)966177ab passed12 preservation checks, seven closed streams and caller restoration. Releaseb017b970 remains undeployed. USB now also runsc73/3cb after preserving update and wide smoke. Its full100 completed two functional tests in143.721s;14 endpoint checks and exact caller restoration passed, actualreturn25725. One strict timing analysis retains100/100/100 cycles,301 snapshots and2,864 frames without loss. All p95 overrun gates fail at33.868478/7.002024/5.479587ms, and navigationp99 42.329196ms fails16.666667ms at60Hz. No performance pass is claimed.

The [completed753 native analysis](https://github.com/SmallThingz/control/blob/104ec7f8dc2fc20f29a07e51f58d18268c2f0b54/docs/qa/20261125-753-native-navigation-analysis-01/README.md)7f2f592e contains70 target samples. Four first-frame overruns and failed full100 gates remain. App-binding/component-refresh source audits found no safe useful patch; the toolbar surface discrepancy remains unexplained. Smoke tests do not establish full UI/performance acceptance.

The corrected floating runner is independently clear. New actual Reverb CM evidence identified an internal-child accessibility assertion; the one-line public-button correction is sealedc338 and independently reviewed0a7a8e3e. The corrected fixture APKf39eeed0 and helper/combined seal are producer-confirmed complete; all original audit failures remain. The complete6ef floating operator is independently source-clear and archived69995473. Actual execution is blocked by RD404 tunnel_client_not_seen/DC-32603: cloud has only3MiB of partial APK chunks, with no complete APK/helper export. Do not rebuild/reseal; resume existing artifact retrieval and literal binding, then fresh CM admission under existing authorization. Production40b5 is unchanged. Five mounted methods remain compiled-not-run; build/compile success cannot replace execution.

Real connected MCP and active recovery remain blocked by legitimate issuer403, exposed connector metadata and lack of independent same-CM recovery. **Production readiness remains unaccepted.** The [current handoff](CONTROL_HANDOFF_20261125.md) records exact owners and next actions. The following paragraphs retain earlier checkpoints; their then-current device/source/build statements are historical.

Current USB QA is **d3e8eef4 / source7530138 / library7e4b0c** after a verified same-key update and readable wide fit. Owned37363 closed and14 checks passed; exact caller restored. Its unchanged full100 completed two functional tests in145.556s;14 checks passed, caller restored and actualreturn25489 went to Reverb. Timing analysis still fails all three p95 gates and navigation p99. CM now also runs **d3e8eef4 / source7530138 / library7e4b0c**; preserving updates, all three numeric methods in0.067s and narrow wide Home/Settings smoke passed. All12 processes drained, caller restored and CM released; root verified71 [actual packet](https://github.com/SmallThingz/control/blob/104ec7f8dc2fc20f29a07e51f58d18268c2f0b54/docs/qa/20261125-srgb-cm-01/README.md) payloads. Its builds/signing and57 targeted JVM tests passed. CM's wider floating Provider selection→Undo now passed: ChatGPT restored, Apply disabled, task8888 closed, caller restored,12 checks true and15 streams drained. Root verified [the evidence](https://github.com/SmallThingz/control/blob/104ec7f8dc2fc20f29a07e51f58d18268c2f0b54/docs/qa/20261125-b4-cm-provider-ui-01/README.md). Original UI-driver failures remain retained. The preceding spacing fixture's two Android geometry methods passed in0.582s; that earlier result is not a new candidate numeric pass.

**Performance remains failing.** [Actual753 full100](https://github.com/SmallThingz/control/blob/104ec7f8dc2fc20f29a07e51f58d18268c2f0b54/docs/qa/20261125-srgb-channel-full100-analysis-01/README.md) retains all100/100/100 cycles,301 snapshots and2,874 frames, including two unattributed callbacks. P95 overruns31.878325/7.693275/4.837437ms all fail; navigationp99 40.314659ms fails. The unpaired comparison establishes no causal patch effect. B4's full100 passed two functional tests/145.361s and retained100/100/100 cycles,301 snapshots,2,901 frames. P95 overruns32.937940/7.595913/4.959149ms all fail; navigationp99 40.278249ms fails the unchanged16.666667ms budget at60Hz. Fourteen scoped endpoint checks passed; raw registry equality is not claimed. [Actual full100](https://github.com/SmallThingz/control/blob/104ec7f8dc2fc20f29a07e51f58d18268c2f0b54/docs/qa/20261125-hidden-controller-full100-analysis-01/README.md) and [ordinary analysis](https://github.com/SmallThingz/control/blob/104ec7f8dc2fc20f29a07e51f58d18268c2f0b54/docs/qa/20261125-b4-normal-navigation-analysis-01/README.md) remain separate: the latter finds18.277/18.910ms CPU Running in Back handlers and four first-frame overruns, without isolating a causal patch effect.

The first native capability diagnostic held before measured navigation on an unexpected lazy-property value. Exact capture and owned service were stopped, original properties restored, task37361 closed and14 checks passed; actual return25415 went to AllDoc. The property-only cleanup failed and a separately guarded ordinary init stop was necessary. All failures and the637,323-byte diagnostic remain retained; no native navigation or performance pass is claimed. The [analysis](https://github.com/SmallThingz/control/blob/104ec7f8dc2fc20f29a07e51f58d18268c2f0b54/docs/qa/20261125-b4-native-capability-failure-01/README.md) found zero target samples/stacks and8,104 NOT_IN_SCOPE skips; no permission failure or target capability is established. [Cleanup evidence](https://github.com/SmallThingz/control/blob/104ec7f8dc2fc20f29a07e51f58d18268c2f0b54/docs/qa/20261125-native-v4-failed-attempt-cleanup-01/README.md) preserves every failed route. A guarded init-stop derivative passed26 host controls; separate real-producer/single-PID preparation continues host-only.

The next sealed candidate **7530138 / library7e4b0c** uses the exact256-channel luminance table. [Build evidence](https://github.com/SmallThingz/control/blob/104ec7f8dc2fc20f29a07e51f58d18268c2f0b54/docs/qa/20261125-srgb-channel-build/README.md) binds QAd3e8eef4, undeployed release2eeebe74 and numeric fixturee0553260;57 app JVM tests, explicit Android compilation, QA/release signatures and audits passed. Fourteen focused library JVM tests are retained. Three Android numeric methods passed on CM in0.067s. Root verified102 build payloads and48 [observer compatibility/preparation](https://github.com/SmallThingz/control/blob/104ec7f8dc2fc20f29a07e51f58d18268c2f0b54/docs/qa/20261125-observer06-srgb-channel-host/README.md) payloads. USB candidate update/fit and full100 functional tests passed; timing gates still fail. CM numeric execution/export and narrow wide fit completed. Root accepted the [sealed three-method fixture packet](https://github.com/SmallThingz/control/blob/104ec7f8dc2fc20f29a07e51f58d18268c2f0b54/docs/qa/20261125-srgb-numeric-cm-prep/bound/RUN.md), reusing17 parser/46 replacement controls with unchanged functions. The optional outline cache-coherence defect is fixed in40b5aaf and independently cleared for build after15 host cases/70 assertions. Helmholtz builds a direct753 child; five mounted Android methods remain compiled-not-run while Newton implements and Halley reviews the chosen [floating-only fixture protocol](https://github.com/SmallThingz/control/blob/104ec7f8dc2fc20f29a07e51f58d18268c2f0b54/docs/qa/20261125-outline-floating-proposal/README.md). Outline and credential-binding changes are not in installed753.

The corrected753 native V5 diagnostic now completed four ordinary navigation actions with individually reviewed screens. Trace2cf7ae6c… is6,320,232 bytes; exact capture/native cleanup and byte-equal property restoration passed. Task37365 closed,14 endpoint checks passed and actualreturn25571 restored Reverb; root has no phone debt. Planck analyzes the trace, so target sampling and performance are not yet claimed. The independent outline candidate c73aef34/40b5 passed57 app JVM tests; QA/release build/sign/audit continues.

Public MCP handler expiry coverage now passes13 tests, including five new expiry/key-reuse/replacement tests, integratedc432512. Production code is unchanged; original compile failure and final source bindings remain in the [receipt](https://github.com/SmallThingz/control/blob/104ec7f8dc2fc20f29a07e51f58d18268c2f0b54/docs/qa/20261125-request-enable-public-expiry/README.md).

Real connected MCP and active recovery remain blocked by legitimate credential issuanceHTTP403, old exposed connector schema and missing independent same-CM recovery. Production is unchanged. The [current handoff](CONTROL_HANDOFF_20261125.md) records exact artifacts, outcomes, owners and next steps. The paragraphs below retain **historical** earlier checkpoints; statements about their then-current next action are not current admission or acceptance.

Previous built checkpoint: combined candidate **e99027b893339fa7bf0bca0d1e8f4221b2294be9**
(marker lookup plus actual CM Undo-feedback fix), library **a0e6** unchanged,
has completed QA/release builds, signing and audits. All **200 JVM tests** and
explicit Android test compilation passed. Lint has the same 150 warning signatures
and zero errors/fatals. QA is **b13e227f…**, 34,568,537 bytes; release is
**06c4ee6e…**, 34,494,635 bytes, still undeployed. See the
[exact build evidence](https://github.com/SmallThingz/control/blob/104ec7f8dc2fc20f29a07e51f58d18268c2f0b54/docs/qa/20261125-settings-status-build/README.md).

USB b13 update and normal floating Home/Settings fit passed. Two ordinary
Settings/Back cycles produced four root-reviewed expected screens. The trace
is 3,645,145 bytes, SHA256
`f5d923395dd968bc2c69e8209847e8a178af58745acb38b9378ad33b058a2066`.
Fresh app/SF identities agree before/after. The exact capture ended, zero tracing
sessions remained, and the original false property/stopped services were restored.

The [new analysis](https://github.com/SmallThingz/control/blob/104ec7f8dc2fc20f29a07e51f58d18268c2f0b54/docs/qa/20261125-b13-normal-navigation-analysis-01/README.md)
finds lower Settings pre-frame main Running in both observations:
**48.430/20.943 → 10.978/13.875 ms**. Residual RenderThread DrawFrames is
**15.610/14.015 ms**. All 69 app frames remain: four deadline-miss labels and 65
buffer-stuffing labels, the latter with on-time finish. Config semantics match;
no-flush/discard flags, incomplete RenderThread coverage, temporal association
and unpaired four-input comparison remain limits. This is neither isolated
marker attribution nor acceptance of the original performance workload. The
next diagnostic is method sampling on unchanged b13, with native rendering cost
separately unresolved.

USB cleanup completed after two pre-input guard failures: foreign Email
instrumentation, then historical external-activity hash drift. Fresh read-only
reconciliation and exact owned-task closure preserved the new foreign snapshot,
original Launcher, target, observer, public/production samples and IME. Historical
foreign-record preservation is explicitly not claimed; cause of the intervening
drift is unresolved. Both expired lease releases returned INVALID_ARGUMENT.
No Control USB job, UI or restoration debt remains; the phone was yielded.

CM 903 local description/Deny/Allow/saved-ON/local-OFF flows completed; see
[actual consent evidence](https://github.com/SmallThingz/control/blob/104ec7f8dc2fc20f29a07e51f58d18268c2f0b54/docs/qa/20261124-control-app/bd555-cm-local-integration-01/README.md).
The b13 stale-footer runtime check passed in the persisted wider floating size:
normal Undo after denied Apply clears feedback, switches all three fixtures OFF
and disables Apply. A single normal close followed by read-only reconciliation
restored the incoming caller, preserved all twelve declared checks and unchanged
QA files, and released CM. See [runtime and cleanup](https://github.com/SmallThingz/control/blob/104ec7f8dc2fc20f29a07e51f58d18268c2f0b54/docs/qa/20261124-control-app/e990-cm-undo-runtime-01/README.md).
Connected MCP consent/calls/revocation/recovery
remain blocked by the genuine credential issuer's HTTP403 response and unsupported
externalBridge. Source/native active/inactive support is not evidence of deployed
connector-schema refresh. Production readiness remains **unaccepted**.

The dated checkpoints below are retained history; the
[current handoff](CONTROL_HANDOFF_20261125.md) gives current owners and next work.

At **01:58 UTC**, the marker-only candidate `462b65bd/a0e6` has passed 158 JVM
tests, Android test compilation, QA/release builds, signing and audits. QA is
**c93c1b1c…** and release **126d2c46…**; neither is installed. Lint remains 150
matching warning signatures and zero errors. The ordinary903 trace is captured,
visually reviewed and caller-restored. Its two Settings openings spent
48.430/20.943ms executing on the main thread before the first frame, compared
with 1.292/0.546ms measure/layout inside that frame. Both initial Settings frames
missed deadlines. This identifies a region to investigate, not a Java method or
a measured improvement. Capture configuration warnings and all earlier failed
gates remain retained. The exact marker candidate is being prepared for the same
ordinary-input comparison.

CM's wider floating-window preference is persisted. Plain, absent and long
integration descriptions are visible; normal provider Deny returned to Settings,
with Allow/local-disable QA underway. Full MCP/recovery QA remains blocked by
the absence of a legitimate connector credential: the normal issuance request
returned HTTP403, and the hidden external-bridge path is unsupported by this
artifact. No credential bypass, production update or readiness pass is claimed.

At **2026-11-25 00:56 UTC**, the combined `bd555487/a0e6` QA APK **903efdfc…**
is installed on both CM and USB. USB observer **06fcdc34…** is also installed.
Both USB updates completed at 00:47 with all declared preservation checks passing;
[actual receipts](https://github.com/SmallThingz/control/blob/104ec7f8dc2fc20f29a07e51f58d18268c2f0b54/docs/qa/20261124-control-app/bd555-usb-dual-update-01/README.md)
retain their private-data and point-sampling limits. CM's update completed with
exit0, closed EOF and twelve preservation checks passing. Fresh903 normal fit,
provider/recovery flows and the combined performance workload remain in progress.
Production release **fc44e597…** remains undeployed and unaccepted.

The source candidate is merged and pushed on `codex/resume-control-ui` at
`31cbe7e`; signed artifacts retain source identity `bd555487`. Exact app/observer
proofs, update packets and workload inputs are bound. Normal-input performance
controller and trace analysis work proceed independently; no old failed gate is
reclassified as a pass. See the [current continuation](CONTROL_HANDOFF_20261125.md)
for ownership and the external CM schema-deployment limitation.

At **01:03 UTC**, new903 normal Home/Settings fit and the full observer06
workload completed. Two JUnit tests passed in 145.711 seconds; all fourteen
endpoint checks passed, with the incoming caller restored. The exact recording
contains 300 cycles, 301 snapshots, 2,903 frames and no recorder loss. One strict
analysis still fails all p95 overrun gates: **34.114171ms navigation, 7.280563ms
editing, 5.238484ms theme**. Navigation p99 fails; editing/theme p99 pass.
[Actual new-candidate analysis](https://github.com/SmallThingz/control/blob/104ec7f8dc2fc20f29a07e51f58d18268c2f0b54/docs/qa/20261124-control-app/bd555-usb-active-lifecycle-diagnostic-01/README.md)
and [normal fit](https://github.com/SmallThingz/control/blob/104ec7f8dc2fc20f29a07e51f58d18268c2f0b54/docs/qa/20261125-bd555-observer06-manual-fit-01/README.md) preserve
source identities, failures and limits. No causal speedup or production acceptance
is inferred. A separate normal-input baseline/candidate comparison is now the
next performance investigation; provider consent and recovery remain open.

## Retained earlier checkpoints

At the **2026-11-25 00:18 UTC** checkpoint, eleven workers cover separate
implementation, build, review, proof and device lanes. USB remains on F1
`fa370c/a0e6` with observer9b; CM remains on `e4/e17`. F1's actual normal Home
and Settings fit passed, followed by normal closure of owned task37203. The
full workload passed two JUnit tests in 147.738 seconds and all fourteen
postchecks; the original ZFM caller was restored and USB released. Averroes
independently owns CM operations, with Halley providing source support.

The next isolated candidate includes Newton's
`bdbdd8c`, `ebb54eb`, `f8020d9` retire stale MCP routes and handle binding death
(29 focused host tests), and Darwin's `db2dcee` preserves the persisted run grant
when the opening native listener dies (18 final targeted tests and five exact
call-site checks, following 59 initial checks). Planck's `264344f` preserves the
same ordered credential actions while eliminating intermediate lists. These
changes are combined at **`bd555487b3c746c65006b606fe1dab2ac7197977`**, with
library a0e6 unchanged, and published on `codex/final-lifecycle-candidate-20261125`.
The exact combined candidate passed 143 JVM tests and its QA build, including
explicit Android test compilation and lint. By 00:27 UTC its QA and production
release builds, signing and audits were complete. QA is **903efdfc…**, 34,568,537
bytes; production release is **fc44e597…**, 34,494,635 bytes. Both have zero lint
errors/fatals and the same 150 warning signatures as e4. The
[exact build archive](https://github.com/SmallThingz/control/blob/104ec7f8dc2fc20f29a07e51f58d18268c2f0b54/docs/qa/20261124-control-app/final-lifecycle-bd555-build/README.md)
records those outcomes. At that build checkpoint neither artifact was installed
or runtime-qualified; subsequent QA installations are recorded above.
Separately, test-only commit4534da1 passed eight request-enable host tests and
one public HTTP transport test against freshly compiled unchanged production
code. Actual Android consent and external connector deployment remain open.

F1's single decoded/strictly analyzed recording has no workload or structural
issues and no recorder loss, but p95 frame-overrun gates still fail: navigation
**35.184874ms**, editing **9.90696ms**, theme **11.101611ms**. The raw stream is
4,263,337 bytes, SHA256 **bf3e420eb2ead21b6ef42c378c0a719839e2c7711dd580faccd6c6f79b11f346**.
The new candidate will be measured with the separate revised observer06 after
exact artifact binding. Any resulting difference will describe the combined
candidate, not isolate a causal F1 speedup. Accepted campaign slots remain
**0/12** and production readiness is still unaccepted.

The earlier e4 app freeze was **`e4c20fbc9f47c9e24ac130fb42bb85cf97798ed9`**,
with library **`e17bec64e38a2d4f1758f993dc1199a57b321a1a`** unchanged.

The current e4 checkpoint has a **built, signed and audited release, undeployed**;
**accepted exact-QA offline identity proof**; **signed QA installed on CM and USB**; and
**CM Home and USB Home/Settings visual fit**, plus **one passing USB private
normal-resume test** and **one passing USB physical IME test**. Provider flows,
active recovery and performance remain open; production readiness is **unaccepted**. See the
[CM evidence and pending gates](https://github.com/SmallThingz/control/blob/104ec7f8dc2fc20f29a07e51f58d18268c2f0b54/docs/qa/20261124-control-app/e4c20fb-home-visual/PENDING_GATES.md)
and [USB installation and pending gates](https://github.com/SmallThingz/control/blob/104ec7f8dc2fc20f29a07e51f58d18268c2f0b54/docs/qa/20261124-control-app/e4c20fb-usb-install-01/README.md).

At the **23:38 UTC** checkpoint, the actual USB app is **e047/fa370c/a0e6**;
CM remains **f233/e4/e17**. The normal same-key USB replacement preserved QA
UID11519, observer 9b/UID11522, production public identity, focus, selected IME
and external Activity identities. Check/stage/install exited0 with 8/8, 8/8 and
7/7 checks respectively. Fresh F1 visible-fit and performance checks remain open.
Normal notification Allow and onboarding reached Home, then Settings. The
[retained visual-fit packet](https://github.com/SmallThingz/control/blob/104ec7f8dc2fc20f29a07e51f58d18268c2f0b54/docs/qa/20261124-control-app/e4c20fb-usb-manual-fit/ROOT_NOTES.md)
binds the wider, shorter **1000 × 1600 / 421 dpi / rotation 0 / display 0** window
at **[40,300,1040,1900]**. This establishes effective freeform operation on USB;
the earlier feature/setting discrepancy remains historical. Root read the
enabled empty editors, disabled Apply and unchecked request setting through
both the visible UI and its hierarchy. No credentials were entered or applied.

Root closed only its uniquely owned USB task37023 through normal shell task
removal. The immediate check caught its STOPPING/finishing transition and is
retained separately; a later read confirmed no QA activity, task or window.
The [private observer installation](https://github.com/SmallThingz/control/blob/104ec7f8dc2fc20f29a07e51f58d18268c2f0b54/docs/qa/20261124-control-app/e4c20fb-usb-private-observer-install-01/README.md)
preserves exact observer **2fc8**, QA UID11519 and production public samples.
The independent whole-class normal-resume run then passed **1 test in 2.447s**:
draft retention through Activity recreation, preference persistence through
relaunch, and restoration of the tested preferences. All four owned Activities
were handled and private display547 was released.

The [root result and follow-up checks](https://github.com/SmallThingz/control/blob/104ec7f8dc2fc20f29a07e51f58d18268c2f0b54/docs/qa/20261124-control-app/e4c20fb-usb-manual-fit/functional-followup.json)
record all ten checks passing, including no remaining QA windows/tasks or
instrumentation, unchanged primary Reverb focus, selected/hidden IME, external
Activity identities, device identity and production public samples. These are
bounded functional and point-sample results, not physical IME or performance
acceptance. Hidden CM task8831 remains untouched.

The separate USB observer source **dd3080a48a7a317eb1b7935ba13021ab46a8fe1a**
binds protocol **external-floating-fresh-v4** to the measured tuple. Its isolated
build/signing and exact candidate/baseline symbol proof passed; 19 protected
compiled classes, including the metric classes, are unchanged. The
[observer replacement](https://github.com/SmallThingz/control/blob/104ec7f8dc2fc20f29a07e51f58d18268c2f0b54/docs/qa/20261124-control-app/e4c20fb-usb-physical-observer-update-01/README.md)
installed signed **a78a1dfa…**, preserving observer UID11522 and target UID11519.
The [shell launcher](https://github.com/SmallThingz/control/blob/104ec7f8dc2fc20f29a07e51f58d18268c2f0b54/docs/qa/20261124-control-app/e4c20fb-usb-floating-helper/README.md)
uses normal shell UID2000 and the exact measured bounds.

The actual physical IME test completed **1 test in 1.167s** at 22:01 UTC.
The existing Futo keyboard served the actual Settings editor and became visible;
app InputConnection edits and NEXT/DONE actions passed. The runner observed
1000 × 1600 / 421 dpi / rotation0 / display0 and zero focus losses. It cleaned
only owned task37082. Root reconciliation passed all **16 checks**, including
complete raw transport, the named JUnit result, unchanged selected IME, restored
focus, unchanged external Activity identities and production public samples.
This verifies keyboard binding/visibility and synthetic app InputConnection
protocol; it does not claim keyboard-generated typing or performance acceptance.
The [exact IME evidence](https://github.com/SmallThingz/control/blob/104ec7f8dc2fc20f29a07e51f58d18268c2f0b54/docs/qa/20261124-control-app/e4c20fb-usb-physical-ime-01/README.md)
retains the full raw stream and root reconciliation.

The separate full-workload USB active diagnostic completed **2 JUnit tests in
153.668s**, with all **100 navigation + 100 edit/Undo + 100 theme-draft/Undo**
cycles complete. The runner reports no workload failures, recorder closed and
owned task37084 closed. Root reconciliation passed **19/19 checks**, including
unchanged device/production samples, app/observer identities, external Activity
identities, focus and selected IME. Raw stdout is **4,228,059 bytes**, SHA256
**814280c82b54a79aebfced6c6e907913ac82d9e01ef0c97c6e05dd6a0ff9a503**,
retained on RD in `usb-qa-e4-20261124/active-diagnostic-01`; stderr is empty.

The exact d52cda78 driver had 16 passing host controls and an independent clear
source review before this run. This first USB diagnostic used no trace and no
idle block. All five exports decoded and matched their original hashes. The original
strict report retains its unsupported USB-v4 contract result; the independently
reviewed source-bound v4 analyzer extension is separate. Existing component
checks found **2,488 frames / 301 snapshots / 4,217 rows**, zero recorder losses,
errors, duplicate/unknown timeline IDs or unattributed frames, and no block or
environment/cycle issues. However, candidate p95 frame overruns were **39.83ms
navigation / 8.56ms editing / 26.51ms theme**, exceeding the existing zero-overrun
target. This diagnostic grants no performance acceptance or campaign slot.
The [compact retained result](https://github.com/SmallThingz/control/blob/104ec7f8dc2fc20f29a07e51f58d18268c2f0b54/docs/qa/20261124-control-app/e4c20fb-usb-active-diagnostic-01/README.md)
keeps the original failures and evidence boundaries.

A separate CPU-profiled full workload passed **2 tests / 154.739s**. Root's
15 postchecks passed, including QA cleanup, focus/IME and device/production
preservation. A 14.983s userspace profile captured **3,317 samples with 347 kernel
samples lost**, with 8KiB stacks and no callchain joining. Its partial sample
report attributes much captured main-thread CPU to the test's repeated
`ControlPhysicalPerfTest.find/findIn` accessibility traversal. This identifies
concrete observer overhead; it does not establish whole-workload causal shares
or an app-only performance defect. The independently reviewed observer change
**adffb568dc02518e9e5538bf7fd04a9063756d4e** batches read-only semantic lookups
while preserving actions, state checks, cycles, snapshots, metric collection
and gates. Its 51 focused positive checks passed and six mutated variants were
rejected. The isolated build, signing audit and exact two-app identity proof
completed. Signed observer **9b752d1cc2ad53cd0ec13a736d34eb35631da5462e5b267c3be1a68c88ba6f6f**
was installed on USB with UID11522 preserved. Product e4/e17 is unchanged.

The subsequent untraced full workload completed **2 JUnit tests in 147.619s**:
100 navigation, 100 edit/Undo and 100 theme-draft/Undo cycles, 700 actions and
301 snapshots. Root reconciliation passed **14/14 checks**. Raw stdout is
**4,261,789 bytes**, SHA256
**40a5dfa280cd6b02409228ec13c23e3ef1b4290c30587ad889f4208446412ca5**,
retained on RD under `usb-qa-e4-20261124/active-lookup-diagnostic-01`; stderr is
empty. The single decode and exact-profile strict analysis found no input or
workload issues. Nevertheless, **all three p95 frame-overrun gates fail**:
navigation **35.696ms**, editing **9.218ms**, theme **10.007ms**. Navigation and
theme also fail the p99 gate (44.710ms and 23.475ms). This diagnostic remains
insufficient for qualification and consumes no paired campaign slot. Differences
from the older recording are not controlled evidence of a causal improvement.

A separately reviewed prospective library fix **a0e6cc74e6a5b16e4a4717e614d08aadab02ba88**,
based directly on e17, avoids a redundant icon layout request when density is
unchanged. Six focused host cases pass and four negative variants are rejected.
The isolated Control candidate **fa370c215c4c441ea05ada59a601b2ed08c8e484**
changes only the library pin and its required source inventory from e4. Its QA
build completed with exit0 at **23:08:16 UTC**, including Android test Java
compilation and assembly; source and prior inputs remained unchanged. Unsigned
APK **5e3aa6d321b850189a874d20cbed18d1a5ec15bc6ad12edc3002baa3597ed232**
is **34,547,634 bytes**. Signed QA APK
**e0477f3824f6d75fea817844c328527701163b0003fe84be5ac483d495b61e53**
is **34,564,441 bytes**, with the same 52e QA certificate. Its signing audit and
exact offline two-app proof against the unchanged 9b observer are complete:
67 referenced members per app are supported with no linkage gap. Five hidden
SDK methods and the missing historical baseline configuration remain explicit
limits. The normal USB replacement is complete; fresh visible fit and measurement
remain pending. CM and the main product source freeze remain unchanged.
No Android performance improvement or release acceptance is claimed for that fix.

A separate full workload with the installed 9b observer completed **2 tests in
148.022s**, with **15/15 root postchecks** passing. A finite **14.9891s** CPU
sample recorded 3,013 samples and lost 316 kernel samples. Its bounded report
still identifies substantial accessibility traversal in the observer, including
theme-state checks. These overlapping inclusive event weights are not app-only
causal percentages. The recorder exited0, but the wrapper stopped when the
sampling-rate limit was 4750 rather than its expected restoration case of 5000.
Root retained that failure, freshly checked 4750, restored the original 100000
once, and verified 100000/25/516 again after the full workload. The earlier
metadata-path preflight failure and file-mode transfer guard failure also remain
recorded. There is no post-capture process-birth observation. The
[full-workload and partial-profile archive](https://github.com/SmallThingz/control/blob/104ec7f8dc2fc20f29a07e51f58d18268c2f0b54/docs/qa/20261124-control-app/adffb568-usb-active-lookup-profile-cpu-01/README.md)
retains these limits and the exact successful transfer of the 1,453,743-byte CPU
artifact **e27313a097f5b38e9a3885790d956373634f5088f8aadd10c871c0924ff03893**.
Further observer batching is frozen at **3d8c0c57e83ab33636f6cac4164e55d814f6aa90**
with 93 focused positive checks and eight rejected compiling mutations. Its
isolated build/signing/audit is complete: signed observer **06fcdc34…**, 836,385
bytes, all 13 metrics classes unchanged and 53 archive checks passing. Exact
new-observer artifact proof proceeds in parallel; it is not installed. F1 candidate
measurement will keep the installed 9b observer to separate product and observer
changes. A separate proposed node-creation shortcut was rejected because child
enumeration callbacks could change live parent semantics and hide ambiguity.

CM's root-private provider-test backend is staged and its actual Python runtime
verified. No provider credential, normal Start, consent or tool call has occurred
in this stage. The first new-window read-only probe stopped before launch on an
unrecognized HyperOS dump prefix; its failure is retained. A narrowly corrected
parser passed the subsequent core projection, but the optional placement mapper
stopped on system input rows with empty frames. A direct core launch with
manually qualified fresh placement is available. The latest actual manual
placement read at **23:23 UTC** found portrait display0, hidden IME, Brave as
background and a small CM window above the proposed QA placement. Its read-only
stream completed with exit0 and empty closed EOF. The first direct launch held before dispatch on `ambiguous_task`: the parser
misattributed task summaries repeated after `ActivityTaskSupervisor state:` to
the last primary display. A narrow section-boundary fix passed eight new parser
controls and 22 retained core checks. A fresh placement read observed the CM
mini-window moved to physical [877,151,1182,639], with IME hidden. Its position
is preserved. The second launch held before dispatch on an OEM display-header newline issue.
An exact null-IME/header normalization passed eight focused controls and 22
retained core guards. The third launch then correctly held before dispatch when
the user changed orientation. Later reads observed further user window changes;
no new QA window or input has been sent by root. Averroes now owns fresh CM
floating-window fitting and real provider/recovery flows. Root’s read-only
focus/orientation/context streams are terminal and drained; the third launch’s
original exit1/closed output is known, but its delayed first empty-EOF receipt
returned INVALID_ARGUMENT and is not claimed as observed. An earlier
read-only manual02 request lost its continuation proof during runtime reset; its
terminal outcome remains unknown and it was not replayed. Hidden task8831 remains
untouched; fresh prelaunch checks pin the current windows and display profile,
then actual physical bounds and visible fit must be checked before input.

The profiler's max-sampling-rate endpoint changed from 100000 to 5000. Root
retained that failed preservation assertion, freshly checked 5000, then restored
100000 once and verified readback; CPU percent25 and locked-memory516 remained
unchanged. Original untraced data remains separate from profiling evidence.
The fresh post-workload read also matches the original sampling policy. The
[profile evidence archive](https://github.com/SmallThingz/control/blob/104ec7f8dc2fc20f29a07e51f58d18268c2f0b54/docs/qa/20261124-control-app/e4c20fb-usb-active-profile-cpu-01/README.md)
retains the original policy-preservation failure, restoration and partial-sample
limitations alongside the successful workload and cleanup checks.
USB root identity was verified through one `/vendor/xbin/su -c /system/bin/id`
probe with eight passing postchecks; this granted no app permission or runtime
acceptance. Campaign2 remains **0/12**; provider flows, active recovery and
production readiness remain open.

Root reports P3 fixed by **`43c0363`** (separate Settings/provider-consent
request-code ranges), P2 fixed by **`38c0ac4`** (recheck installations after
tool collection), and **`e4c20fb`** preserving an empty active catalog without
rescanning after final admission. Source peer review is clear with that
correction; **10 focused host discovery tests pass**. The actual five pure
request-code JUnit cases also pass; their unchanged collision regression fails
against the reconstructed original range as expected
([retained results](https://github.com/SmallThingz/control/blob/104ec7f8dc2fc20f29a07e51f58d18268c2f0b54/.tmp/consent-codes-host-e4/README.md)). DC read the existing
RD workspace after the RD connector timed out; that transport fallback did not
restart the build.

The coordinator's e4 live-status observation records the
**full JVM stage passing**, exit **0**, completed **19:54:06 UTC**: **636 app tests
across 90 suites** and **561 library tests across 93 suites**, with **zero failures,
errors or skips** in both groups. Those JVM results remain unchanged.

The QA stage began **19:54:10 UTC** and **failed**, terminal **20:06:08 UTC**,
exit **1** (`stage_failed:qa:1`). The coordinator reports that the Gradle daemon
disappeared after assemble; the underlying cause remains **pending diagnosis**.
The [failed run and diagnostic packet](https://github.com/SmallThingz/control/blob/104ec7f8dc2fc20f29a07e51f58d18268c2f0b54/docs/qa/20261124-control-app/e4c20fb-rd-build-attempt1/README.md)
are preserved. The named daemon is absent; no fatal diagnostic was found, and
cumulative OOM counters do not establish a cause. That attempt remains failed;
the subsequent recovery does not relabel it or resolve its cause.

The separate [QA-only recovery 1 packet](https://github.com/SmallThingz/control/blob/104ec7f8dc2fc20f29a07e51f58d18268c2f0b54/docs/qa/20261124-control-app/e4c20fb-rd-build-recovery1/README.md)
records **exit 0**, **7m 35s**, QA completion **20:19:41 UTC**, driver terminal
**20:19:50 UTC**, on unchanged e4/e17 source. The same five QA tasks pass,
including lint, QA/AndroidTest models, AndroidTest Java compilation and assembly.
The exact new lint XML verifies **150 warnings / zero errors**. The original
**636 app / 561 library JVM results are retained, not rerun**. Subsequent capture
and archive preparation both exit **0**, with no blockers; public receipts bind
the completed command, source inventories, mapping/configuration and snapshot.

The unsigned recovery APK is still
**`682d85334e5d0caf58b237028896f1fbd805cd67915c1761f5d2e9097a038341`**,
**34,547,602 bytes**: the same bytes whose provisional transfer was paused at
the failed-attempt checkpoint, now bound to the successful recovery's provenance.
The failure's independently retained copy and failed outcome remain preserved.
That small public recovery archive includes eleven selected RD receipts/logs plus
handoff/lint. The full **231-member** packet and APK/mapping/JAR/source payload
hashes are producer bindings in that packet; the separate offline proof below
records independent verification of its actual inputs. The recovery capture
checkpoint has no signed QA or device action. Later signing/install/release
outcomes follow in separate packets; physical flow, IME, performance, active
recovery and production acceptance remain open.

The [completed e4 release](https://github.com/SmallThingz/control/blob/104ec7f8dc2fc20f29a07e51f58d18268c2f0b54/docs/qa/20261124-control-app/e4c20fb-rd-release/README.md)
build passes in **7m 51s**, exit **0**, with **150 lint warnings / zero errors**;
signing and bounded audits pass, completed **20:33:11 UTC**. Signed release APK
**`7243010c02afa6b52d95ebb3fcfb4e38b76f5f7ed248c67db2075e38e62ba11c`**,
**34,490,539 bytes**, certificate **`7ec1120a…`**, remains **unpublished and
undeployed**. These static release checks do not establish runtime acceptance.

The [completed exact-e4 offline proof](https://github.com/SmallThingz/control/blob/104ec7f8dc2fc20f29a07e51f58d18268c2f0b54/docs/qa/20261124-control-app/common-v8-e4c20fb-proof/replay-f23305fa/README.md)
accepts **symbol/declaration identity** for signed QA **`f23305fa…`** against the
common-v8 observer **`bf76b282…`**. Both baseline/candidate APK/DEX linkage checks
have zero missing entries. The original baseline compiled-configuration gap and
**five unverified hidden SDK methods** remain explicit. This is not invocation,
reflection, device, physical-flow, active-recovery or performance acceptance.

The later [signed e4 QA and inactive-update packet](https://github.com/SmallThingz/control/blob/104ec7f8dc2fc20f29a07e51f58d18268c2f0b54/docs/qa/20261124-control-app/e4c20fb-qa-installed/README.md)
records signed **`f23305fa1652303d7d1855ffece459188a9dafc9c168459f54f138badf023c4e`**,
**34,564,441 bytes**, matching QA **`52e99e…`** certificate, signing/audit exit
**0**, and successful phone upload with the expected hash. The normal inactive
update completes **exit 0, output closed**, around **20:28 UTC** by coordinator
report: **12/12 collector comparisons pass**, including preserved QA UID/stable
file hashes, onboarding hash observed, inactive before/after and equal production
identity/process/listener endpoint samples. This establishes the reported e4 QA
installation on CM; the public summary does not include raw before/after snapshots.
Byte equality is not semantic migration acceptance; sample equality is not
continuous isolation. **`runtime_recovery_established:false`** and
**`production_ready:false`** remain explicit. At that update checkpoint, root
reported two launcher guard gaps fixed but not yet executed. The later Home v2
launch below is actual launch evidence, not proof of all guard branches.

The [actual Home v2 visual receipt](https://github.com/SmallThingz/control/blob/104ec7f8dc2fc20f29a07e51f58d18268c2f0b54/docs/qa/20261124-control-app/e4c20fb-home-visual/README.md)
records **exit 0**, drained output, new task **8831**, root Activity **167045163**,
caller UID **0 / `com.android.shell`**, initially **freeform, size 1**. Fresh
admission used portrait **1220 × 1952 / 464 dpi / rotation 0**, bounds
**[0,250]–[1220,2202]**; matched physical frame **[0,250]–[854,1616]**, UID
**10716**, PID **17791**. Root visually confirms readable, unclipped, unobscured
Home controls; Settings is visible but **not reviewed**, and empty editors/IME
are **not tested**. Preservation comparisons are collector-reported passing;
`same_apk_reinstall:true` is an equality label, **not an installation action**.
Image **`ab169303…`** stays phone-only; no first-frame timing claim is made.

At **20:39:20 UTC**, the same task/Activity is **hidden, fullscreen, size 1**,
with no matched QA input window. Root reports **no click, Back, resize, close or
other owned UI action after launch**. Selected and active CM snapshots returned
**unavailable**; their cause and the hidden-state change remain **unclassified**,
without establishing a QA defect or identifying an actor. Root preserves the
hidden state without relaunch and coordinated for other-owner context. This later state does
not expand the initial Home fit into Settings, IME, full-flow or performance
qualification.

The coordinator reports the prepared **Settings click guard review clear, but
not executed**. This is guard-review status; Settings navigation, editor/credential
inspection and IME remain untested in the current physical flow.

The [device-separation receipt](https://github.com/SmallThingz/control/blob/104ec7f8dc2fc20f29a07e51f58d18268c2f0b54/.tmp/control-usb-e4/device-separation.json) in
**`6ac8192`** identifies the physical USB **M2101K7BG** as distinct from CM.
Initial coordinator capability observations report **API 36, arm64, 1080 × 2400**, effective
density **421**, and shell UID **2000**. A **`su` → `magisk`** entry exists but was
**not invoked**; USB root access was unverified at that earlier checkpoint; the later identity-only probe above records its actual availability. The global freeform setting
is **1**, while the package feature reports **false**. At that initial checkpoint,
effective freeform support was unverified; the later actual launch above resolves
that runtime question. USB root access was unverified at that earlier checkpoint; the later identity-only probe above records its actual availability.

The [host-staging receipt](https://github.com/SmallThingz/control/blob/104ec7f8dc2fc20f29a07e51f58d18268c2f0b54/.tmp/control-usb-e4/host-staging.json) binds exact QA
**`f23305fa…`**, common-v8 observer **`bf76b282…`** and baseline **`eae025ec…`** in the
RD host's `.tmp/usb-qa-e4-20261124` namespace. That earlier checkpoint was **host
staging only**, with no USB installation, UI action or runtime execution.

The subsequent [USB fresh-install packet](https://github.com/SmallThingz/control/blob/104ec7f8dc2fc20f29a07e51f58d18268c2f0b54/docs/qa/20261124-control-app/e4c20fb-usb-install-01/README.md)
records actual **check, stage and install terminal exit 0**, exact **`f23305fa…` /
34,564,441 bytes**, and QA **absent → installed for user 0**. Each phase reports
equal device identity and production public samples: shell-readable package/APK,
AM process records and service metadata, **point samples only**. Private app data
is inaccessible; no preservation or migration qualification follows. The
coordinator reports QA UID **11519**, production UID **11316**, installed PM hash
**`f23305fa…`**, and claim release reference **23635**. The private install/identity
receipt hashes are retained as supplied bindings, without their payloads.

The packet preserves exact installer source **`f6f85f45…`**, its corrected peer
review, the original **false-empty collector failure**, the initial test-file
syntax failure, **13 passing host tests** and the later **one focused guard pass**
as separate invocations. Earlier review/compatibility-pending labels remain
historical. No archivist rerun occurred. The mutable launch helper is excluded.
At that installation checkpoint, root reported **no USB UI, Android root, grants
or Settings actions**. Effective freeform was then unverified; the existing CM observer is
**not qualified for USB geometry**. No CM result transfers into a USB runtime or
performance pass; both devices' remaining qualification gates stay open.

The completed **107/e17** artifacts, library ART measurements and manual Home
observations below remain historical, with their original scopes. They do not
qualify the new app freeze. Owned fresh onboarding, Settings/IME/input,
performance, active recovery and final production acceptance remain open.

### Historical 107/e17 artifacts and runtime evidence

The retained tested app is
**`10707630765ddbe92544a5a4858d6809295f4015`**, pinning library
**`e17bec64e38a2d4f1758f993dc1199a57b321a1a`** with **924 source entries**.
Its onboarding source review was clear at that checkpoint. Relative to the
preceding `d3b` pin, the change corrects only the scroll regression fixture's bounds via
`getDrawingRect` after scrolling; production fix `ae8` is unchanged. Original
test `cb8` remains in history; corrected `5efa` is integrated through `e17`.
Publication/source review alone is not runtime acceptance; the bounded new
results below remain separate from full physical-flow qualification.

This artifact predates the P2 post-tools installation recheck and P3 request-code
fixes. Its Settings range **`0x4000–0x7fff`** overlapped approval range
**`0x6400–0x67ff`** at **launch 9,217**; its installation snapshot could become
stale during tool collection. The fixes belong to the new source freeze above.

The [new QA signing/audit packet](https://github.com/SmallThingz/control/blob/104ec7f8dc2fc20f29a07e51f58d18268c2f0b54/docs/qa/20261124-control-app/final-107-qa-signing/README.md)
binds signed QA **`090166fa97d7ee13b2a8c724ed3e2faa37e99625f55845d52bea5a277e09705a`**,
**34,564,441 bytes**, matching **`52e99e…`** QA certificate, version **36**,
non-debuggable/profileable packaging and audit/signing exit **0**. Root reports
the **8m 49s QA-stage pass**, **621 app / 561 library JVM tests**, zero failures;
the final build packet and [completed offline artifact review](https://github.com/SmallThingz/control/blob/104ec7f8dc2fc20f29a07e51f58d18268c2f0b54/docs/qa/20261124-control-app/common-v8-1070763-proof/replay-090166fa/result.json)
are retained separately. The exact candidate and baseline both link against
the common-v8 observer with no missing entries. Independent review verified
the 1,475 app and 924 library source hashes and eight shared JAR identities.
This is symbol/declaration proof; five hidden SDK methods remain unverified,
and the original baseline compiled configuration remains unavailable.
The [completed 107 release packet](https://github.com/SmallThingz/control/blob/104ec7f8dc2fc20f29a07e51f58d18268c2f0b54/docs/qa/20261124-control-app/final-107-release/README.md)
now records build/signing/audit exit **0**, lint **150 warnings / zero errors**,
build-wrapper completion **19:29:00 UTC**, signing completion **19:29:56 UTC**.
Signed RD APK **`c8febafa695a0a1de2e1717908cdc81a5c116019044c85b01c88251586270ad1`**,
**34,490,539 bytes**, has the **`7ec1120a…`** certificate and passing preview/current
production-mode packaging audits. RD reports **121 payload entries unchanged**
and mapping pairing retained. Local checks verify public receipts, not the
untransferred APK/mapping payloads. This historical release remains **unpublished,
undeployed and unaccepted**; no APK transfer or deployment is claimed.
Root also reports umask fix
`3d93522`: **67 host tests plus three root CLI integration passes (0.034 s)**,
adapter unchanged; those host checks are not a physical/performance campaign.

The [actual QA update and CM headless packet](https://github.com/SmallThingz/control/blob/104ec7f8dc2fc20f29a07e51f58d18268c2f0b54/docs/qa/20261124-control-app/final-107-update-headless/README.md)
records successful `439…` → `090…` replacement, after sample **19:07:00.352 UTC**:
UID **10716** and the one sampled **134-byte** QA background preference file are
preserved, QA service is absent, and production/process/listener point samples
match. QA PID changes **25334 → 10866**. This is inactive replacement evidence,
not active recovery, continuous isolation or continuity with removed UID 10709.

Library APK **`be3acbba8be12487520c9a0fe8d47f7ef906ab0d90f385512c33f15e3d67e8c0`**,
**16,062,877 bytes**, is actually installed as **`smallthingz.ui.test`**, UID
**10719**, self-targeted `AndroidJUnitRunner`, v2 signer **`8f5ae8…`**.
Both onboarding-layout regression methods **pass on CM ART**, **0.418 s**,
`OK (2 tests)`, terminal **-1**, complete stdout, empty stderr, driver exit **0**.
Raw stdout SHA-256 is **`18f6c3424d852f1565a3731ae0566eab856315bf885d8e2abc6019d80e2737e1`**.
Test identity and public QA/production/listener endpoints match; test Activity/
window inventories are empty before/after, with unchanged focus fingerprints.
These are **headless real-View measurements in the library test package**, not
physical app rendering, actual permission actions or full onboarding proof.
The earlier **18:43** absence preflight remains an earlier no-install observation.

The [later manual checkpoints](https://github.com/SmallThingz/control/blob/104ec7f8dc2fc20f29a07e51f58d18268c2f0b54/docs/qa/20261124-control-app/final-107-manual-1924/README.md)
retain the initial improved view: task **8821**, UID **10716**, PID **10866**,
freeform **1220 × 1952 / 464 dpi / rotation 0**, all three permission rows and
a small Continue control. PiP overlaps Notifications and QA is unfocused;
**no unobscured fit is established**. Root's only focus attempt expired its
lease at the first assertion, **before any input**. At **19:16:27**, the same
task was externally moved/shrunk and showed Connection setup. At **19:21–22**,
it was externally fullscreen, **size 2**, with a second PhoneActivity record
**4707370**; phone-only image **`cc76e3d7…`** shows QA Settings/integration
descriptions under an unrelated floating dictation overlap. QA is unfocused;
the selected UI snapshot exposes only `ScrollArea`. A preceding input-window
filter's empty result used the wrong line format and does not prove absence.

At **19:24:04 UTC**, root read only the exact QA `shared_prefs/rc.onboarding.xml`
boolean **`complete=true`**. This establishes reported persisted completion
state, **not a root-owned Continue, Set up later, Home transition or full fresh
flow**. The actor/cause of the state/window changes is unknown; root reports no
QA input. Recording is active (`recording_empty=false`), IME is hidden and an
unrelated app has focus, so root preserves the user-adjusted window and defers
input during actual voice use. Images remain phone-only. At that checkpoint,
physical fit, IME, performance and active recovery remained pending;
production readiness is **unaccepted**. UIDs/tasks are observations, not
hardcoded admission guards.
All original `67361ac` / `439…` failures and earlier bounded passes remain below;
the new evidence does not rewrite their outcomes or establish a complete flow.

The later [normal Home floating launch](https://github.com/SmallThingz/control/blob/104ec7f8dc2fc20f29a07e51f58d18268c2f0b54/docs/qa/20261124-control-app/final-107-home-fit/README.md)
created separate task **8822**, initially size **1**, UID **10716**, PID **10866**,
QA focus window **2762020**, physical frame **[0,250]–[854,1616]**. Root visually
observed **all Home controls readable, unclipped and without overlap on QA
content**, reporting logical **1220 × 1952 / 464 dpi / rotation 0**, about **0.7**
physical/logical scale. Image **`18449371…`** remains phone-only; this is bounded
Home fit, not compositor first-frame proof or full normal-flow acceptance.
At **19:28:40**, root reports unrelated focus/audio active and no current selected
snapshot; no root Settings/IME/input followed. Root reports claims released at
**19:29**, which is not a task-removal receipt. At **19:30:36**, the same task has
size **4**, retaining original Activity **155216186** plus three others.
The [19:37:39 caller-origin selection](https://github.com/SmallThingz/control/blob/104ec7f8dc2fc20f29a07e51f58d18268c2f0b54/docs/qa/20261124-control-app/final-107-home-origins/README.md)
identifies the additions as launched by UID **10158 / `com.miui.home`**, while
the original came from UID **0 / `com.android.shell`**. Caller origin is now
established; the initiating human/automation mechanism remains unknown.
Preserve the task with launcher-started Activities. These observations do not
establish later ownership, Settings/IME/input, performance or readiness.

### Historical 67361ac build artifacts

The preceding owned RD QA/release artifacts are bound to
**`67361ac238073f0810562f89a7963f65b5189846`**, including the post-call unknown-outcome
fix and native numeric-size normalization. The
[completed QA build](https://github.com/SmallThingz/control/blob/104ec7f8dc2fc20f29a07e51f58d18268c2f0b54/docs/qa/20261124-control-app/final-673-qa-build/README.md)
passes in **24m 20s**, exit 0; lint XML verifies **150 warnings / zero errors**.
All **1,263** captured file hashes match both the RD source and exact Git blobs.
QA provenance/results were preserved before release completion. The separate
[final release build and public audits](https://github.com/SmallThingz/control/blob/104ec7f8dc2fc20f29a07e51f58d18268c2f0b54/docs/qa/20261124-control-app/final-673-release/README.md)
now retain the actual **7m 38s**, exit **0**, full release-lint result:
**150 warnings / zero errors**. Signed production-package APK
**`d9ed757dc6097fb1773cde825a2f3d852b50e7c7b2f0e767caf01caa83bc3da7`**
is **34,490,539 bytes**, certificate **`7ec1120a…`**, version **36 / `0.1.0`**;
both bounded audits pass. The exact APK and mapping were rehashed on RD.
Producer **preview mode**, **`production:false`**, **`published:false`** remain
explicit. This is no production installation, runtime or readiness acceptance.

### Historical 439 installation: blocking fresh-onboarding UI failure

The [new-install and fresh-onboarding packet](https://github.com/SmallThingz/control/blob/104ec7f8dc2fc20f29a07e51f58d18268c2f0b54/docs/qa/20261124-control-app/final-673-new-install-onboarding/README.md)
records exact QA **`43960d59…`** newly installed at **18:19 UTC**, UID **10716**,
empty sampled QA files and absent service. Production/process/listener point
samples match. This follows actual exact-QA package/data absence: the final-v8
[IME attempt 1 failed before launch](https://github.com/SmallThingz/control/blob/104ec7f8dc2fc20f29a07e51f58d18268c2f0b54/docs/qa/20261124-control-app/final-673-ime-v8-attempt1/README.md)
at `q.snapshot` / **`package_uid_unresolved`**, without install/launch/input.
The removal actor/cause is not established. **There is no historical migration
continuity, and UID-10709 runtime passes do not transfer to UID 10716.**

After a separate rotation-1 guard failure before launch, a normal portrait
launch created task **8818**, ActivityRecord **75053386**, PID **25334**, UID
**10716**, mode **5**, initial logical **1220 × 1952 / 464 dpi / rotation 0**
at **[0,250]–[1220,2202]**. Root's first and settled visual reviews confirm a
**blocking oversized Continue-only onboarding layout**. Onboarding is
**incomplete**; earlier post-onboarding flows did not test this fresh-data case.
No Continue click, notification-prompt interaction, provider grant/call or owned
UI input after launch occurred. Images **`d4afb574…`** and **`fcb49807…`** remain
phone-only; source cause is under investigation, not inferred from geometry.

The first read-only settled metadata reader failed with **IndexError**. Its
corrected read identifies the same task/Activity/PID/UID with later InputDispatcher
frame **[130,423]–[570,1127]**. Root reports external adjustment; no actor or
causal relationship to the visual failure is assigned. The sole cleanup request
was **rejected before execution** (`INVALID_ARGUMENT`, cwd missing leading slash),
so **no removal occurred**. The externally adjusted window is preserved.
These operator errors, the geometry change and the actual UI failure remain
distinct. Endpoint, IME, performance and active recovery gates remain open.
See the [current evidence index](https://github.com/SmallThingz/control/blob/104ec7f8dc2fc20f29a07e51f58d18268c2f0b54/docs/qa/20261124-control-app/final-evidence-index/README.md)
and [pending gates](https://github.com/SmallThingz/control/blob/104ec7f8dc2fc20f29a07e51f58d18268c2f0b54/docs/qa/20261124-control-app/final-evidence-index/PENDING_GATES.md).

### Retained host tests and prior installation evidence

The [final native host run](https://github.com/SmallThingz/control/blob/104ec7f8dc2fc20f29a07e51f58d18268c2f0b54/docs/qa/20261124-control-app/native-626cd0c-final/README.md)
at test revision **`626cd0c`** passes **199 tests**, zero failures/ignored/filters,
with format and doc checks passing (zero doc cases). All five boundary
regressions pass; all eight memory writers succeed, with no busy result or retry
exercised. Its only committed native difference from `67361ac` is the memory
test; app trees match. Later `46ebcec` commits the disclosed host temporary-path
fixture correction. The [original native 198/1 failure and later 199-pass recheck](https://github.com/SmallThingz/control/blob/104ec7f8dc2fc20f29a07e51f58d18268c2f0b54/docs/qa/20261124-control-app/native-67361ac-rechecks/README.md)
remain distinct; the original failure's cause is **unclassified**, not declared
resolved by the later passes.

Signed QA **`43960d5946cdb8fbf075b6f62ca3d0ebb3fa34d2e2a61f1dce95595416243628`**
was installed over `9beca481…` in the **prior UID-10709 installation**:
[signing, audit, update and fit evidence](https://github.com/SmallThingz/control/blob/104ec7f8dc2fc20f29a07e51f58d18268c2f0b54/docs/qa/20261124-control-app/final-673-installed-fit/README.md).
The 34,564,441-byte APK has the matching QA **`52e99e…`** certificate, version
**36 / `0.1.0-uiqa.cloud`**, non-debuggable/profileable packaging, arm64 native
payload and no bootstrap credential assets. All **12/12** inactive-service
update checks reproduce: UID **10709**, five QA preference files and sampled
production/listener state are preserved. QA process **17582** appears after the
update; service and QA listener endpoints remain absent. This is not active
transport recovery or complete semantic migration acceptance.

In that prior installation, one normal, non-instrumented Home launch fit at
rotation **1**, logical **1220 × 1830**, density **464**, task **8810**. Root visually reviewed readable
Home content at approximately **0.57 scale**, with **no resize or input**;
image **`37cbf9c5…`** stays phone-only and is not a compositor first-frame claim.
The initial cleanup regex failed before action. The single corrected removal
returned exit 0 with immediate **`gone:false`**; a read-only follow-up records
task absence at **17:44:35.055407 UTC**, without another removal. QA files and
production/listener point samples match. Those operator/collector observations
are not classified as app failures or rewritten as an immediate cleanup pass.

The [synthetic provider fixture's installation and portrait fit](https://github.com/SmallThingz/control/blob/104ec7f8dc2fc20f29a07e51f58d18268c2f0b54/docs/qa/20261124-control-app/provider-fixture-install-fit/README.md)
remain separate evidence (task **8809**, subsequently removed). They establish
no provider grants or calls. The prior-installation
[private-v6 offline, network and normal-resume runs](https://github.com/SmallThingz/control/blob/104ec7f8dc2fc20f29a07e51f58d18268c2f0b54/docs/qa/20261124-control-app/final-673-private-v6/README.md)
on **`43960d59…` / observer `2deb9da6…`**, UID **10709**, each pass one JUnit test
and report 6/6 collector checks true, exit 0. They record 16/15/26 ordered phases and
runner-reported release of owned displays **295/296/297**. Four checks per run
reproduce from stdout; primary/production-process endpoint equality remains
collector-reported without the underlying snapshots in this packet. These are
bounded private-display flows, not physical IME, performance or active recovery;
the historical empty-history and v4 failures retain their separate boundaries.

The [v8 observer build and actual non-UI contract run](https://github.com/SmallThingz/control/blob/104ec7f8dc2fc20f29a07e51f58d18268c2f0b54/docs/qa/20261124-control-app/physical-floating-v8/README.md)
remain **partial and unaccepted overall**. Source **`3c81366`**, unchanged, builds
observer **`bf76b282…`** in **2m 42s**; all 543 source hashes match. Its only app
changes are two Android-test files, with no main-app source change. Actual
**11 JUnit tests pass in the prior UID-10709 installation**, but the collector
reports **`passed:false`** because
**`primary_samples_equal=false`**. It reports zero owned Activities/rejected
creations, cleanup, and unchanged QA files/production/listener samples. No cause
is assigned to the mismatch; raw endpoint snapshots are not supplied here.

At that earlier checkpoint, a separate read-only preflight observed portrait
rotation **0** and an IME shown during actual use, so visible interactions were
held. No v8 IME/performance workload had run. The later failed IME preflight and
new installation above remain separate. Prospective binder **`common-v8-01`** at rotation
**1** is not an executed workload and will be superseded with fresh qualified
geometry without rotating the phone. That later observation does not explain
the earlier primary mismatch. New-feature denial/approval/call/revocation flows,
performance and active recovery remain open; qualification continues.

The latest [JVM v3 snapshot passes 621 tests in 88 suites](https://github.com/SmallThingz/control/blob/104ec7f8dc2fc20f29a07e51f58d18268c2f0b54/docs/qa/20261124-control-app/plugin-candidate-jvm-v3/README.md)
on **`a758641`** after the post-call fix, zero failures/errors/skips, exit 0 and
unchanged source. All **477 scoped input hashes** match; per-file summary totals
reproduce. The log records **54s**, completed **17:02:36 UTC**. All **88 original
XML files** in the retained 49,806-byte archive now independently match their
recorded hashes/counts, confirming 621/88/0/0/0 without reading live outputs or
rerunning tests. All **477** scoped hashes also match the final `67361ac` build
inventory. Independently changing physical/native source is outside the JVM
snapshot and is qualified only by its separate receipts above.

## Historical evidence — prior candidates and attempts

The following records retain their original candidate/source boundaries and
earlier pending or uninstalled states. Current artifact and qualification status
is stated above; old runtime passes are not transferred to the new app.

The [QA-only v2 build](https://github.com/SmallThingz/control/blob/104ec7f8dc2fc20f29a07e51f58d18268c2f0b54/docs/qa/20261124-control-app/plugin-candidate-qa-v2/README.md)
on **`1ac4a80`** passes in **5m 18s**, exit 0, unchanged source; all 545 inputs
match, including the 476-input 616-test snapshot. QA lint records 151 warnings;
root reports zero errors. Signed QA **`bd4aea6f…`** (34,560,345 bytes) and observer
**`2176278e…`** (832,289 bytes) match retained hashes/signer receipts. Their
symbolic ABI pairing has zero missing types/methods/fields, with five hidden
framework methods unverified. **That QA APK was provisional and was not accepted
or installed**; the P2 fixes superseded it. The later 621-test result did not
rebuild it; the archived v7 device runs target old **`9beca481…`**.

The [JVM v2 run passes 616 tests in 87 suites](https://github.com/SmallThingz/control/blob/104ec7f8dc2fc20f29a07e51f58d18268c2f0b54/docs/qa/20261124-control-app/plugin-candidate-jvm-v2/README.md)
on **`1ac4a80`**, with zero failures/errors/skips, exit 0 and unchanged source.
All **476 captured main/JVM/build-configuration hashes** match that commit;
the suite totals reproduce. The log records **1m 3s**, completed **16:49:13 UTC**.
Physical harness inputs are excluded from that source scope. All 87 XML files
in the retained pre-overwrite archive now independently match the recorded
hashes/counts; no live output was read or test rerun. **No final new-feature APK is
accepted by this evidence.**

The preceding integrated description/mode/MCP snapshot has a separate
[595-test JVM pass in 85 suites](https://github.com/SmallThingz/control/blob/104ec7f8dc2fc20f29a07e51f58d18268c2f0b54/docs/qa/20261124-control-app/plugin-candidate-jvm/README.md)
on **`2a4d310`**, zero failures/errors/skips, exit 0 and unchanged source.
All 474 captured main/JVM/build-configuration hashes match that commit; suite
summary arithmetic reproduces the totals. The physical harness is outside that
source snapshot, and individual XML files were not re-read during archive work.
The log records **1m 35s**, completed **16:34:24 UTC**. The subsequent full
[app/release/test/lint build from `01719e0` FAILED](https://github.com/SmallThingz/control/blob/104ec7f8dc2fc20f29a07e51f58d18268c2f0b54/docs/qa/20261124-control-app/plugin-candidate-build-attempt1/README.md)
in **4m 15s**, exit **1**, unchanged source; all 543 captured hashes match that
commit and its 474 main/JVM inputs match the passing snapshot. `:app:packageUiQa`
reported a missing baseline-profile `.dm`; `:app:compileReleaseKotlin` reported
`IO_ERROR` / `Permission denied`. Root reports zero cloud free space during the
attempt. **No new candidate APK was accepted or installed.** The exact failed
log/result and subsequent three-directory generated-release-copy cleanup receipt
are retained. The cleanup inventory totals **200,149,176 bytes** and excludes
Gradle caches, native compiler outputs, canonical runtimes and the QA variant.

At that earlier checkpoint, new feature code was implemented but **not
device-verified**. The 595-test
snapshot remains bound to `2a4d310`, before native legacy defaults `9733543`,
empty-cursor fix `0997ffb` and later budget changes. Root has integrated client
`ae738da`, PhoneSession `1c79a23` (origin `515e928`) and fixture `1d7e829`
(origin `3bb9156`). JVM v2 passes on `1ac4a80`, and v3 passes on `a758641` as
recorded above; the earlier 595-test result is not extended to either later
source. A final new-feature APK and device qualification were then pending;
the current `43960d59…` update/fit result is recorded above, with functional,
performance and active-recovery qualification still open.

The [physical-v7 observer build](https://github.com/SmallThingz/control/blob/104ec7f8dc2fc20f29a07e51f58d18268c2f0b54/docs/qa/20261124-control-app/physical-floating-v7/README.md)
now **passes in 3m 14s**, exit 0 with unchanged source **`7bab758`**; all 543
captured input hashes match. Signed observer **`2176278e…`**, **832,289 bytes**,
has a reverified matching QA signature and a symbolic ABI pass against old
app **`9beca481…`**, with zero missing types/methods/fields and five hidden
framework methods still unverified. Exact raw/receipt review now verifies
**11 non-UI passes (0.083 s, 10/10 checks) and one IME pass (3.629 s, 9/9 checks)**
on **old app `9beca481…`**. Raw hashes are `8e5a7afe…` (11,588 bytes) and
`474ec194…` (26,444 bytes). The IME run records nine ordered phases, task **8807**,
matching pre/post-create logical geometry, existing keyboard binding/visibility
and separate direct `InputConnection` checks. **Keyboard-origin composition was
not exercised.** Cleanup/unchanged IME are reported, QA task inventories return
empty, and all five preference-file samples plus production/listener identities
match across point samples. The shared-ABI snapshot now matches 42 classfiles,
four models and its 75-type rule inventory; retained diagnostics keep the existing
five-hidden-method limitation.

The external capture tagged `physical_float_before_visible`, image hash
**`c3a870bf…`**, is delayed **Settings Tunnel ID plus IME**, as root visually
reviewed. It is **not first-frame or Home-fit evidence**. The runner does not
independently verify OEM visual scale. All image bytes remain phone-only, and the
IME receipt's unrelated foreground identifier is reduced to a hash. These results
do not imply production, new-feature device, performance or active-recovery
qualification; the preserved v6 failure remains a separate historical run.
The [four-artifact relocation receipt](https://github.com/SmallThingz/control/blob/104ec7f8dc2fc20f29a07e51f58d18268c2f0b54/docs/qa/20261124-control-app/discovery-candidate-signing/artifact-relocation-fourth.json)
records verified RD retention of old APKs before exact cloud duplicate removal;
these artifacts are retained, not lost. These JVM receipts make no new-feature
phone or release-artifact claim.

The earlier `9beca481…` discovery candidate has **passing build/static and inactive-update
evidence, an unresolved private-v4 normal-resume failure, and a later bounded
private-v5 normal-resume pass**. Physical-v6's non-UI contract suite also passes.
The private-v5 offline attempt failed its empty-history fixture expectation;
both later **private-v6 explicit existing-history flows pass** on app `9beca481…`.
The later **physical-floating-v6 IME attempt 2 fails before visibility/editor
admission**, despite process exit 0; its runner reports cleanup and unchanged IME.
A manual portrait first-layout launch and targeted task cleanup are recorded;
broader UI, recovery and performance acceptance remain open. Later description,
mode and MCP feature work is not covered by this candidate's
evidence. Control
`0948e62` / library `b264272` builds QA, release and physical-test artifacts,
QA lint and release vital lint with exit 0 and `source_unchanged=true`, completed
at **15:03:42 UTC**. The discovery fix integrates as `a3aae84`, retaining
isolated origin `f583ee4`; provider metadata discovery has its own serial worker,
while credential loading and consent retain their existing worker and guards.
No phone performance improvement has been measured.

- **553 JVM tests pass in 82 suites**, with zero failures, errors or skips,
  including all four delayed-discovery/retirement/retry regressions. This host
  run completed at **14:51:58 UTC** on `a3aae84` with unchanged source; build
  `0948e62` records identical main/JVM sources and independently captured harness
  inputs. [Unit summary](https://github.com/SmallThingz/control/blob/104ec7f8dc2fc20f29a07e51f58d18268c2f0b54/docs/qa/20261124-control-app/discovery-candidate/unit-summary.json),
  [unit result](https://github.com/SmallThingz/control/blob/104ec7f8dc2fc20f29a07e51f58d18268c2f0b54/docs/qa/20261124-control-app/discovery-candidate/unit-result.json),
  [unit source](https://github.com/SmallThingz/control/blob/104ec7f8dc2fc20f29a07e51f58d18268c2f0b54/docs/qa/20261124-control-app/discovery-candidate/unit-source.json),
  [build source](https://github.com/SmallThingz/control/blob/104ec7f8dc2fc20f29a07e51f58d18268c2f0b54/docs/qa/20261124-control-app/discovery-candidate/build-source.json) and
  [build result](https://github.com/SmallThingz/control/blob/104ec7f8dc2fc20f29a07e51f58d18268c2f0b54/docs/qa/20261124-control-app/discovery-candidate/build-result.json)
  are retained in the [durable evidence bundle](https://github.com/SmallThingz/control/blob/104ec7f8dc2fc20f29a07e51f58d18268c2f0b54/docs/qa/20261124-control-app/discovery-candidate/README.md).
- Signed QA **`9beca481…`** and physical observer **`cfd85478…`** have saved
  signature-verification receipts and [exact artifact identities](https://github.com/SmallThingz/control/blob/104ec7f8dc2fc20f29a07e51f58d18268c2f0b54/docs/qa/20261124-control-app/discovery-candidate/artifact-identity.json).
  The QA [packaging audit](https://github.com/SmallThingz/control/blob/104ec7f8dc2fc20f29a07e51f58d18268c2f0b54/docs/qa/20261124-control-app/discovery-candidate/app-audit.json)
  passes signature, manifest, credential-asset absence and 16 KiB checks.
  This QA audit is separate from the completed [production signing qualification](https://github.com/SmallThingz/control/blob/104ec7f8dc2fc20f29a07e51f58d18268c2f0b54/docs/qa/20261124-control-app/discovery-candidate-signing/README.md):
  release `c2f6adc1…`, certificate `7ec1120a…`, version code 36, arm64-only,
  non-debuggable/non-profileable, with no bootstrap credential assets. That
  packaging/signing qualification includes no production installation or runtime pass.
- The [physical pairing](https://github.com/SmallThingz/control/blob/104ec7f8dc2fc20f29a07e51f58d18268c2f0b54/docs/qa/20261124-control-app/discovery-candidate/candidate-physical-abi.json)
  and [private-v4 pairing](https://github.com/SmallThingz/control/blob/104ec7f8dc2fc20f29a07e51f58d18268c2f0b54/docs/qa/20261124-control-app/discovery-candidate/candidate-private-v4-abi.json)
  each pass bounded symbolic ABI checks with zero missing types, methods or fields;
  **five hidden framework methods remain unverified** in each. Access, invocation
  kind, reflection and execution remain outside those checks.
- QA lint is **0 errors / 151 warnings**. The verified
  local-only [compiled-model/report archive](../.tmp/control-discovery-candidate/compiled-models-and-reports.tar.gz)
  contains 241 entries (607,766 bytes; SHA-256
  `5d43ad9a3b1e2ce6af9cf425625a8067cadfb2f680629f4f1013cf6deaebb1b0`).
  [Archive verification](https://github.com/SmallThingz/control/blob/104ec7f8dc2fc20f29a07e51f58d18268c2f0b54/docs/qa/20261124-control-app/discovery-candidate/archive-result.json)
  also records verified mapping archives. These are preserved build outputs,
  not device execution evidence.

**QA `9beca481…` is now installed** over 52e `34dd5021…` by one reported
`pm install -r --user 0` invocation. All **12 inactive-update checks pass**:
QA UID 10709 and all five captured preference files are preserved; production
APK/process and 8765/8766 listener identities match across the two samples.
QA service and 18765/18766 listeners are absent in both samples. The
[update archive](https://github.com/SmallThingz/control/blob/104ec7f8dc2fc20f29a07e51f58d18268c2f0b54/docs/qa/20261124-control-app/discovery-inactive-update/README.md)
preserves the exact reported command, unchanged receipts, manifest and collector
hash, explicitly measured **after** the run. This is data-preserving inactive
replacement evidence, not active transport recovery or continuous isolation.

The new **private-v4 normal-resume attempt FAILED** on QA `9beca481…` with
observer `cb2aa0ed…`. The first recreation inherited and verified its window;
the second reached `Activity creation outside admitted QA display` and
`Process crashed.` There is no JUnit pass or cleanup receipt. The
[failed-attempt archive](https://github.com/SmallThingz/control/blob/104ec7f8dc2fc20f29a07e51f58d18268c2f0b54/docs/qa/20261124-control-app/discovery-normal-resume-attempt1/README.md)
preserves the raw transcript (SHA-256 `b3f948d0…`) and original failed result.
The coordinator later found display 290 absent from current AM/WM state; this
does not establish in-run cleanup. Task 8794 was identified as `com.miui.home`
MAIN/LAUNCHER, flags `0x10200000`, distinct from harness `0x18800000`, and was
left untouched. **No causal attribution to that task is established.** The
admission failure remains under investigation. No provider token has been
entered and no active QA service has been established.

The later [private-v5 diagnostic run](https://github.com/SmallThingz/control/blob/104ec7f8dc2fc20f29a07e51f58d18268c2f0b54/docs/qa/20261124-control-app/private-v5/README.md)
passes **one normal-resume test in 6.441 seconds**, all six recorded checks and
26 ordered phases, with four owned Activities and the runner's display-291
release receipt. App `9beca481…` remains unchanged; observer `2e323147…` was
built from **`ce6206d`**, with 537 captured inputs matching that commit and a
44-second unchanged-source build. The original command record's `babed5d`
label is retained beside its correction; Git comparison confirms that it is
a documentation-only descendant of the actual build source. The change adds
test admission diagnostics, not a production app bugfix. **The preceding v4
failure is not established as fixed or explained.** Its failed record remains
intact. Primary metadata checks are point samples. The later saved
[external cleanup observation](https://github.com/SmallThingz/control/blob/104ec7f8dc2fc20f29a07e51f58d18268c2f0b54/docs/qa/20261124-control-app/private-v5/external-cleanup-and-launch-help.jsonl)
records no matching current display-291 lines in filtered AM/WM results; it
does not contain complete raw inventories or the filtering implementation.
The runner release receipt and later external observation remain separate.
This is bounded recreation/preferences coverage, not floating UI or performance
acceptance.

The subsequent [private-v5 offline attempt](https://github.com/SmallThingz/control/blob/104ec7f8dc2fc20f29a07e51f58d18268c2f0b54/docs/qa/20261124-control-app/private-v5-offline-attempt1/README.md)
**FAILED: one test, one failure**, in 3.387 seconds, at
`Missing visible semantic TEXT: rc_browser_history_empty`. Read-only fixture
metadata records one retained public example visit; its browser XML hash
`0b2c7949…` matches both before/after samples. The executed original test requires
empty history. This establishes a fixture-state mismatch, **not an app rendering
bug**; history is preserved, and the failed raw output remains intact. The
runner reports display 292 released, but the batch did not complete. The original
empty-history tests and failed evidence remain unchanged. This failure and the
unresolved private-v4 failure remain separate from the new selections below.

Both [private-v6 existing-history selections](https://github.com/SmallThingz/control/blob/104ec7f8dc2fc20f29a07e51f58d18268c2f0b54/docs/qa/20261124-control-app/private-v6/README.md)
now **PASS: one test and all six recorded checks each**, on unchanged app
`9beca481…` and observer `2deb9da6…` (828,193 bytes). Observer build source is
**`1399105`**: all 539 captured inputs match, with a 47-second unchanged-source
build and matching signature/75-type symbolic ABI receipts. Offline completes
in **3.420 seconds**, with 16 ordered phases and the runner's display-293 release;
network completes in **3.178 seconds**, with 15 phases and display-294 release.
These are JUnit durations, not performance measurements. Exact raw hashes are
`f1223b95…` (25,204 bytes) and `e5cd657a…` (23,850 bytes), respectively.
Offline preserves all five captured preference-file samples. Network preserves
four, including browser history; only `WebViewChromiumPrefs.xml` changes from
298 to 361 bytes, with no contents or cause inferred. Both retain the known
single public example visit without clearing history. Network covers public
HTTPS, same-document history, app Back and renderer Forward/tab restoration;
it does not qualify the app Forward/History popup. Production/focus/IME checks
remain point samples, and cleanup here is the runner receipt, without an
external AM/WM snapshot. These passes do not resolve private-v4, replace the
failed empty-history result, qualify physical UI/performance/active recovery,
or cover the new description/mode/MCP implementation work.

The [physical-floating-v5 bundle](https://github.com/SmallThingz/control/blob/104ec7f8dc2fc20f29a07e51f58d18268c2f0b54/docs/qa/20261124-control-app/physical-floating-v5/README.md)
records **11 non-UI contract tests passing in 0.089 seconds**, all nine recorded
checks, zero owned Activities and zero rejected creations. Observer `00136736…`
was built from `f39799b`; all 537 source hashes match, and the build/signature,
candidate/baseline symbolic ABI, generated rules and local compiled evidence
are retained. This fresh-process contract pass does not establish actual
floating placement, first visibility, starting-preview fit or performance.
The actual [physical-floating-v6 IME attempt 2](https://github.com/SmallThingz/control/blob/104ec7f8dc2fc20f29a07e51f58d18268c2f0b54/docs/qa/20261124-control-app/physical-floating-v6-ime-attempt2/README.md)
**FAILED: one test, one failure**, in 1.444 seconds, on `9beca481…` / observer
`6f6a6f80…`. One normal fresh-process external helper launch reached pre-onCreate
`verifyWindow`, which rejected the selected **1220 × 1830 / 464 dpi / rotation 3**
contract. Neither the before-visible nor editor-bound phase occurred. The raw
output is 18,927 bytes, SHA-256 `f33cbb6a…`; process exit 0 and terminal code 0
do not make this a pass. The exact failing geometry/state operand is not recorded,
and diagnosis remains open. Cleanup and unchanged IME selection are reported;
QA task inventories are empty before/after, with production/listener samples
equal and all five preference-file samples preserved. These are point checks.
[Attempt 1's exact stderr/source](https://github.com/SmallThingz/control/blob/104ec7f8dc2fc20f29a07e51f58d18268c2f0b54/docs/qa/20261124-control-app/physical-floating-v6-ime-attempt1/README.md)
separately establish a blocked preflight before install/instrumentation/launch:
`AssertionError: QA inventory changed` at the strict `[8804]` assertion on line
32. The stderr is 229 bytes, hash `22adb090…`; no executed JUnit result follows.
Only the collector directory and expected inventory changed for attempt 2.
A [separately archived manual landscape fit pass](https://github.com/SmallThingz/control/blob/104ec7f8dc2fc20f29a07e51f58d18268c2f0b54/docs/qa/20261124-control-app/manual-landscape-first-layout/README.md)
binds task **8805**, ActivityRecord **49207515**, window **efd4013**, PID **31581**,
UID **10709**, root launch flags `0x18000000`, logical **1220 × 1830 / 421 × 631 dp**
at density 464/rotation 3, and screen bounds **[1020,80]–[1716,1124]** at about
**0.57 scale**. InputDispatcher's **[80,996]–[1124,1692]** frame uses natural
portrait coordinates, with its separate `globalScale=1`; it is not the landscape
screen rectangle. Root visually verified complete readable fit. Exact task-8805
cleanup reports exit 0, target absent and unchanged foreground fingerprints;
no input/resize was sent. Pre-existing task 8804 was excluded from new-task
selection, with no attribution for its later disappearance. The PNG remains
phone-only, hash `320bd0eb…`; this manual result does not qualify the failed
instrumentation flow or new feature work.

The newer [physical-floating-v6 bundle](https://github.com/SmallThingz/control/blob/104ec7f8dc2fc20f29a07e51f58d18268c2f0b54/docs/qa/20261124-control-app/physical-floating-v6/README.md)
records **11 Android non-UI contract tests passing in 0.041 seconds**, all nine
recorded checks, and a separately archived fresh **98-test offline Python pass**.
Observer `6f6a6f80…` is bound to source `4002634`; all 537 captured hashes match,
with unchanged-source build, signature, candidate ABI and 75-type generated
boundary evidence. The actual invocation uses the historical portrait tuple
**1220 × 1952 / 464 dpi / rotation 0** under `external-floating-fresh-v2`.
The tests create zero app Activities and supply no current visual-fit evidence.
Earlier physical observer `cfd85478…` has not run; its fullscreen contract does
not qualify the requested floating layout. The user's preference is
**floating-only**, preserving data and the requested **421 dp width** and
rotation-specific layout, not preserving a PID forever. The coordinator may
normally close the owned QA window and use a fresh instrumentation process.
Bind one saved reference before the run: **1220 × 1830 / 464 dpi / rotation 3**
or **1220 × 1952 / 464 dpi / rotation 0**. Require that exact tuple before
app-window visibility and independently verify unobstructed placement and
displayed scale; do not select a fallback after admission. The coordinator's
preceding visible-launch deferral was due to a focus conflict and no unobstructed
fit area, **not a blanket phone-idle hold**. The subsequent
[single manual explicit-bounds launch succeeded](https://github.com/SmallThingz/control/blob/104ec7f8dc2fc20f29a07e51f58d18268c2f0b54/docs/qa/20261124-control-app/manual-first-layout/README.md)
on QA `9beca481…`, without instrumentation: task 8799, initial logical
1220 × 1952 px / 421 × 673 dp at 464 dpi and rotation 0, physical
854 × 1366 px at approximately 0.7 size ratio. Root visually verified correct
fit/readability before input or correction. The screenshot remains phone-local
because it contains unrelated user UI; its recorded hash is retained.
Later minimization/focus change aborted a guarded scroll before input. No
credential entry, provider save or active QA service is established. The first
cleanup collector failed before removal because it selected a duplicate
hierarchy block, not because a task-identity change was proved. Both the failure
and corrected collector are preserved; the final targeted removal reports task
8799 absent and identical launcher-focus samples. This is manual portrait
first-layout/cleanup evidence, not an instrumented v6 launch or performance pass.
Background private-display checks are not blocked by a blanket idle requirement.
Do not mutate other apps/window settings, substitute fullscreen,
or impose a height from another rotation. The rejected no-restart approach is
abandoned, with earlier failure evidence retained.

Before the update, the coordinator verified restoration of the normal floating
reference with one normal mini-window tap, preserving **QA task 8787, its window
and PID**. At
rotation **270°**, density **464 dpi**, the logical window is **1220 × 1830 px
(421 × 631 dp)**. Its displayed bounds are **[1886,130]–[2582,1174]**, or
**696 × 1044 px** at approximately **0.57 scale**. The inspected screenshot is
fully visible and readable without clipping. These are observed reference
dimensions; 631 dp is not a fixed height for other rotations. The CM
floating-guide Android patch was saved and verified with SHA-256
`3079f8aa1472ca2c52bc9cad4537774e94d11baa01327dd1593c063815ec12b6`.
The **floating-only prospective contract supersedes the previous functional
test contract** for future qualification. Earlier passes remain historical
evidence; this reference restoration is not a new functional, performance or
production-readiness pass.

Historical read-only recovery helper `3052645` added an exact-QA Cloudflare
edge-readiness probe with **19 passing offline mocked tests**, as recorded in
that commit; these tests were not rerun during source cleanup.
The retired [recovery recipe](https://github.com/SmallThingz/control/blob/104ec7f8dc2fc20f29a07e51f58d18268c2f0b54/docs/qa/20261124-control-app/recovery/README.md) and
[helper tests](https://github.com/SmallThingz/control/blob/104ec7f8dc2fc20f29a07e51f58d18268c2f0b54/scripts/qa_recovery_edge_test.py) remain distinct from actual
connector readiness or recovery qualification. **Production readiness remains
unaccepted**; successful floating-window runtime, performance and active recovery
evidence are still required. Inactive candidate installation is now established
within the bounded update evidence above.

The preceding b264 candidate at Control `4eb949c` has a completed **11m 51s** app
build with all 434 captured inputs matching source and an unchanged-source
receipt. Archived XML confirms **549 JVM passes in 81 suites**, QA lint
**0 errors / 151 warnings**. Signed QA `81b4d8f8…` and production candidate
`e0b94b3f…` pass saved signature/packaging audits. Exact private-v4 and physical-v3
observer pairings pass [bounded static checks](https://github.com/SmallThingz/control/blob/104ec7f8dc2fc20f29a07e51f58d18268c2f0b54/docs/qa/20261124-control-app/common-observer-compatibility/README.md);
five hidden framework methods remain unverified per runner. [Current b264 app evidence](https://github.com/SmallThingz/control/blob/104ec7f8dc2fc20f29a07e51f58d18268c2f0b54/docs/qa/20261124-control-app/b264-integrated-candidate/README.md)
preserves full source, signing, audit and compatibility provenance.

- **Normal resume passes one CM test**, 4.768 seconds, all 26 phases and
  display 286 cleanup. This covers post-onboarding draft recreation/Undo and
  preference persistence/restoration, not full fresh onboarding or process death.
- **Offline passes one CM test with private v4**, 6.348 seconds, all 15 phases
  and display 288 cleanup. Observer `cb2aa0ed…` uses harness/build source
  `202e6ec`; signed app `81b4d8f8…`, app source `4eb949c` and library b264 are
  unchanged. The earlier v3 ambiguous-New-tab failure remains archived intact.
- **Public network passes one CM test with the same private v4**, 3.868 seconds,
  all 15 phases and display 289 cleanup. Coverage includes one public HTTPS
  page, same-document history, app Back and tab restoration. Forward uses the
  renderer API; the Forward UI popup, History popup, cross-document navigation
  and redirects remain outside this result.
- **Physical IME binding/direct protocol passes one CM test**, 2.681 seconds,
  six phases, owned cleanup and unchanged selected IME, using common-v3 physical
  observer `360d221f…`. Binding/visibility and direct InputConnection composing,
  selection/delete, NEXT and DONE passed; **keyboard-origin composition was
  not exercised**. Metadata is limited to point samples.
- Library b264 separately passes **561 JVM / 75 CM component tests**, including
  the toolbar state-description regression. All 444 phases and owned cleanup
  are verified; the QA package-absence marker and task-file removal receipt
  are archived in the [library evidence](https://github.com/SmallThingz/control/blob/104ec7f8dc2fc20f29a07e51f58d18268c2f0b54/docs/qa/20261124-cloud-probe/evidence-b264/README.md).

Primary isolation remains **not established** for these app and library runs.
Keyboard-origin composition, broader browser UI/cross-document coverage, paired
performance and active recovery remain separate qualifications. No performance
conclusion follows from the first two physical captures: the baseline stopped
after 85 navigation cycles on focus loss; the candidate completed all 300 cycles
but had five platform frame-report drops and an early geometry transition.
Both remain unqualified, with [raw records and dispositions retained](https://github.com/SmallThingz/control/blob/104ec7f8dc2fc20f29a07e51f58d18268c2f0b54/docs/qa/20261124-control-app/performance/attempts-b264/README.md).
The production
candidate's installation is not established here; **production readiness is not accepted**.

[Baseline/common-observer artifacts](https://github.com/SmallThingz/control/blob/104ec7f8dc2fc20f29a07e51f58d18268c2f0b54/docs/qa/20261124-control-app/performance/baseline-artifacts/README.md)
retain the baseline build, v2 collision failure and earlier bounded v3 checks.
The new b264 pairings above add final-artifact static evidence, not a performance pass.

Baseline app `eae025ec…` with common v3 private observer `06c271ba…` now has
**one normal-resume functional pass**, 6.541 seconds, 26 ordered phases and
display 276 cleanup. [Baseline runtime evidence](https://github.com/SmallThingz/control/blob/104ec7f8dc2fc20f29a07e51f58d18268c2f0b54/docs/qa/20261124-control-app/performance/baseline-artifacts/README.md#baseline-normal-resume-functional-pass-collector-error)
preserves the separate collector error: post-correlation was given equal
QA/primary UID 10709 and rejected it. The saved after file is usage-error text;
the valid later snapshot is unrelated to the test interval. **Isolation remains
unproven**, and this is no performance or future-candidate qualification.

Preceding 52e app artifacts and bounded CM results (historical):

- The integrated 52e app build succeeds with **549 JVM tests in 81 suites**,
  zero failures/errors/skips, QA lint **0 errors / 151 warnings**, and a release
  vital-lint report with no issues. All 434 recorded app inputs match build-start
  `f446ea5` and runtime-equivalent `29f581c`; both private/physical test APKs have
  frozen 19-file manifests at `29f581c`. [Exact 52e app evidence](https://github.com/SmallThingz/control/blob/104ec7f8dc2fc20f29a07e51f58d18268c2f0b54/docs/qa/20261124-control-app/52e-integrated-candidate/README.md)
  preserves source captures, build logs, public signing receipts and audits.
- Signed QA `34dd5021…`, private test `af45caff…`, physical test `ec7b9b20…`
  and production candidate `82881e0e…` have independently verified hashes and
  signatures. App packaging audits pass. Both symbolic app/test ABI checks have
  zero missing symbols, with **five hidden framework methods unverified** each;
  access, invocation kind, reflection and execution remain outside their scope.
  The production candidate is **not installed**.
- **Normal resume passes one actual CM test**, with 26 sequenced phases, four
  owned Activities and display 274 released. This explicit post-onboarding
  fixture covers draft retention across Activity recreation, Undo, preference
  persistence/restoration across Activity relaunches. It does not rerun the full
  fresh-onboarding sequence or prove process-death recovery. Its metadata reports
  an external primary request: primary isolation remains **not established**.
- **Physical IME binding/direct app protocol passes one CM test**, 2.599 seconds,
  six phases, owned cleanup and unchanged selected IME. App `34dd5021…`
  (target source `29f581c`, library 52e) used common v3 observer `360d221f…`
  (harness source `3a937f8`, build base `897b0bc`). Binding/visibility and direct
  InputConnection composing, selection/delete, NEXT and DONE checks passed;
  **keyboard-driven composition was not exercised**. This is no performance
  pass, and the future b264 app requires a separate IME rerun.
- Inactive a39-to-52e QA replacement preserves UID 10709 and the observed
  onboarding file's hash/UID. Production identity, process and listener point
  samples match. The comparison passes but explicitly leaves
  `runtime_recovery_established=false`. The initial collector failure remains
  archived; environment fix `b4edea0` passes 17 synthetic host tests.
- **Offline attempt 4 was admitted and failed one CM test** with `Timed out:
  browser tab count`. All 11 sequenced phases are present; display 275 cleanup
  passed. Sampled primary endpoints are unchanged, but an external primary
  request is recorded and full isolation remains unproven. The cause is under
  investigation; this is not an offline-flow pass. The first three attempts
  remain blocked preflights with no instrumentation, and normal-resume remains
  passed. Network-flow terminal evidence, keyboard-driven composition/accessibility, paired
  performance and active update/recovery qualification remain pending.
- Library 52e's 561 JVM and 74 CM component passes remain [separate component evidence](https://github.com/SmallThingz/control/blob/104ec7f8dc2fc20f29a07e51f58d18268c2f0b54/docs/qa/20261124-cloud-probe/52E_DEVICE_EVIDENCE.md).
  Prior a39 failures are retained below and in their archive. Production is
  unchanged; no whole-task council ballot or production acceptance is implied.

Preceding app checkpoint (historical):

- The [integrated a39 archive](https://github.com/SmallThingz/control/blob/104ec7f8dc2fc20f29a07e51f58d18268c2f0b54/docs/qa/20261124-control-app/a39-integrated-candidate/README.md)
  retains its 549 JVM passes, signed audits and actual startup pass. Its normal
  run passed onboarding/Undo/Back discard, then failed at preserved-window
  recreation; its physical IME run lost focus before Settings. Neither failure
  becomes a full-flow or keyboard pass through the narrower 52e resume result.
- Control `d966090` integrated owner main `1de3e27` with a39 and the retention
  repair. Owner message `22239` accepted that repair and both browser fixes;
  `22245` handed over the CM terminal gap. Runner packaging `15feff4` supplied
  separate private/physical entries. Those historical facts remain distinct
  from the current artifact and runtime qualifications above.

Previous checkpoint (historical):

- Control `d65f7d2` pins published library `a39b436` (921 source digests).
  The immutable library passes **561 JVM tests in 93 suites** and all **nine
  browser attached tests** on CM, including both owner-requested fixes for
  throwing retirement and reentrant action admission. [Exact evidence](https://github.com/SmallThingz/control/blob/104ec7f8dc2fc20f29a07e51f58d18268c2f0b54/docs/qa/20261124-cloud-probe/A39_BROWSER_EVIDENCE.md)
  preserves the unchanged endpoint metadata, new unattributed history events
  and unproven isolation limits. The QA package/display/files are cleaned.
- Prior ad9 passes all **71 device component assertions** and 557 JVM tests.
  [Its receipts](https://github.com/SmallThingz/control/blob/104ec7f8dc2fc20f29a07e51f58d18268c2f0b54/docs/qa/20261124-cloud-probe/AD9_DEVICE_EVIDENCE.md) retain the final
  modal/permission primary-client changes and attribution limits.
- Integrated ad9 app build `18d4256` passes **549 JVM tests**, full QA lint
  (**0 errors, 151 warnings**), minified app/test/release assembly and release
  vital lint (0 errors/warnings). The signed production candidate passes exact
  signer/current-product/version/16 KiB audits. [Candidate evidence](https://github.com/SmallThingz/control/blob/104ec7f8dc2fc20f29a07e51f58d18268c2f0b54/docs/qa/20261124-release-artifacts/ad9-candidate/README.md)
  is artifact acceptance only; the newer a39 pin still needs its final app build.
- Actual QA startup exposed a stripped shared Trace class. Its focused retention
  fix rebuilt and passed the signed QA audit, then exposed missing Kotlin Lambda
  in AndroidX Test startup. [The second failed receipt](https://github.com/SmallThingz/control/blob/104ec7f8dc2fc20f29a07e51f58d18268c2f0b54/docs/qa/20261124-control-app/tracefix-startup-failure/README.md)
  confirms verified identity, no display allocation and unchanged sampled
  primary state. A complete shared-runtime ABI repair is in progress. Normal
  app flows have **not passed** and neither failure is a production app crash.
- Reducer `58adb8e` passes 41 tests, binds either exact QA package, rejects
  mismatched baselines and reports unqualified OEM focus rows honestly.
  [Android 16 IME source review](https://github.com/SmallThingz/control/blob/104ec7f8dc2fc20f29a07e51f58d18268c2f0b54/docs/qa/20261124-control-app/IME_FEASIBILITY.md)
  establishes that the current no-focus-steal display contract cannot qualify
  real keyboard input. A dedicated environment is needed for that evidence.
- Reverb remains active. Owner message `22002` accepts shared modal/request,
  rich-choice and geometry policy; browser implementation objections are fixed
  in a39 and the passing rerun was sent in `22054`. Final browser acceptance
  and the owner's full new library revision/ref remain requested.
- [Paired performance preparation](https://github.com/SmallThingz/control/blob/104ec7f8dc2fc20f29a07e51f58d18268c2f0b54/docs/qa/20261124-control-app/performance/README.md)
  supplies concrete workloads, declared budgets and a validated offline
  analyzer (25 synthetic tests), not runtime measurements. Actual normal flows,
  whole-app performance, real IME/TalkBack, update/recovery and the final common
  council ballot remain open. No production/main merge or live CM update occurred.

The next bullets are the preceding checkpoint and retain their original status.

- Control `8aa311b` pins published library `ad9bb92` (921 digests). Real-device
  fixes include source-alpha preservation, reentrant transcript ownership,
  lossless long-address binding and corrected attached/focused fixture readiness.
  Immutable ad9 library build and corrected device runs are in progress.
- The prior immutable 4dc library passed 557 JVM tests and its Android test APK
  built. Actual 54-case device qualification produced 45 passes and 9 failures,
  retained in [4dc evidence](https://github.com/SmallThingz/control/blob/104ec7f8dc2fc20f29a07e51f58d18268c2f0b54/docs/qa/20261124-cloud-probe/4DC_DEVICE_EVIDENCE.md).
  All QA artifacts were removed, complete phase sequences preserved and lease
  released. The nine failures are not yet counted as fixed device passes.
- [Actual file-helper results](https://github.com/SmallThingz/control/blob/104ec7f8dc2fc20f29a07e51f58d18268c2f0b54/docs/qa/20261124-native-files/DEVICE_RESULTS.md) now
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
- [Public connector provenance](https://github.com/SmallThingz/control/blob/104ec7f8dc2fc20f29a07e51f58d18268c2f0b54/docs/qa/20261124-release-artifacts/README.md) records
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
  [E4 device evidence](https://github.com/SmallThingz/control/blob/104ec7f8dc2fc20f29a07e51f58d18268c2f0b54/docs/qa/20261124-cloud-probe/E4_DEVICE_EVIDENCE.md). Corrected
  immutable `7170223` passed **10/10 sensitive modal and 3/3 permission-focus
  device tests**; full receipts and cleanup are in
  [717 device evidence](https://github.com/SmallThingz/control/blob/104ec7f8dc2fc20f29a07e51f58d18268c2f0b54/docs/qa/20261124-cloud-probe/717_DEVICE_EVIDENCE.md).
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

At the 23:56 UTC coordination checkpoint, the exact F1 normal Home/Settings
helper is staged on RD and source-reviewed, with actual visual observation still
pending. Gallery owns an active USB font/rotation restoration interval, so root
has sent no QA launch or input into that interval. Composite observer06’s offline
two-app proof is complete; prospective update and diagnostic bindings proceed
separately. Root will first measure F1 with unchanged observer9b. New dedicated
workers cover Android MCP lifecycle and background-session restoration; their
prospective source work does not change the installed-artifact claims above.

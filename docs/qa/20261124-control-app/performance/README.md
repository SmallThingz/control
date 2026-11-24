# Actual Control paired performance preparation

**Preparation only, 2026-11-24.** No app capture, device command, build, collector,
native change or production-source change is part of this sidecar. At assignment,
root's actual-app normal flow had **not passed**; the `0b6c7ca` tracing-ABI repair
was building with library `ad9bb92`. Nothing here changes that qualification state.
Earlier 320×720 library/app private-display observations remain diagnostic. They
cannot establish physical-window, real IME, physical input or app performance.

`analyze.py` checks an explicitly declared, homogeneous workload against the
budgets below. It checks supplied identities and hashes local receipts; it cannot
prove that an operator label is true, that an APK came from a source tree, or that
a trace contains the claimed visible state. Root must independently review those
receipts. All three broad acceptance flags in output are **always false**.

## Entry points and equivalent work

Use the actual minified, non-debuggable, profileable app with production Reverb
theme/context, data paths, hierarchy and input routing. Match actual floating
window bounds, insets, density, refresh mode, font/locale, animation scale,
WebView implementation, power/network state, fixture hash and seed. Do not use
`NativeUiAppearance.Default`, replacement activity shells, private members,
manually measured views or forced render loops as substitutes for production.

| Workload / actual source | Smallest equivalent baseline/candidate work and completion proof |
| --- | --- |
| Cold startup: `PhoneActivity.kt:onCreate` (currently line 242), controller reads, hierarchy creation, observers and first `render()` | One launch from a verified absent QA main process to the first presented **ready Home** state. Identical completed-onboarding fixture; separately label onboarding-first-run if measured. Record process birth, launch request and ready-state frame; `Activity.recreate()` is not cold startup. Twenty pairs, one launch per arm per pair. |
| Warm startup: `PhoneActivity.kt:onResume` / `render` (currently line 1697) | Twenty pairs of the same navigation-away/return route, preserving each arm's main PID and birth time. Verify Home is ready and interactive. Do not mix activity creation with resume-only returns. |
| Settings edit/Undo: `PhoneActivity.kt` settings construction (~338), draft/render path, `settingsApplyAvailable` (~1301) | One bounded synthetic edit in an already loaded settings screen, then Undo; same field lengths and visible provider. Exact dirty/enabled state and restored text are completion checks. Keep edit, Undo, Apply and back-warning actions in separate workload IDs; 100 observations **per selected action**. Never aggregate fast actions to hide a slow Apply. |
| Settings Apply / theme / recreation | Apply only noncredential preferences through the real storage callback; verify persisted state after relaunch. Theme and retained focus/recreation use real replacement Activity/window and same visible rows. No acceptance before actual normal-flow correctness succeeds. The existing accessibility driver is not a real IME or physical-touch sample. |
| Browser: `browser/PhoneBrowserView.kt:navigate` (~504), `WebView` creation (~1669), progress (~1805), `onPageCommitVisible` (~2074) | Deferred until actual browser correctness and capture proof exist. Fixed owned local document/assets/hash, tab count and navigation sequence; separate first WebView creation, cached tab switch, long address editing and popup open/close. Match cache state and renderer version. Main-process CPU/PSS does **not** cover renderer/network processes. |
| Transcript: `PhoneCommandTranscriptView.kt:bind` (~268), adapter reuse (~78), `TranscriptRow.show` (~456), full-text sheet (~534) | Deferred until a real, safe production-ingress fixture is proven. Identical visible records/output, emission schedule and scroll anchor. Separate equal snapshots, one output append, expand/collapse, full text and user-scroll-away. Retain 100 rows / 1 MiB history / 8 KiB per output (`PhoneCommandTranscript.kt:115–116,316`). Do not replay backend code inside UI library fixtures. Check content, omission, selection/focus and tail-follow before timing. |
| Steady rendering / transport | Five independent paired 20-second blocks of a **proven actual** workload (for example fixed browser local-page animation or bounded transcript ingress). Match submitted/completed work and animation state. A quiet Home that produces few frames cannot qualify a sustained-render workload. Connected transport must use root-approved QA-owned endpoints and bounded synthetic data; no live user traffic. |
| Lifecycle / resource retention | Five alternating pairs of 20 open/close or recreate cycles, giving 100 numbered cycles per arm while retaining each arm's main process. Same settled post-close state and explicit retiring-owner observation after each cycle. Retire windows, listeners, callbacks and expansion jobs; stable PSS alone is not a leak check. Any process reset invalidates this 100-cycle series. |
| Idle connected / disconnected | Start with one **continuous ten-minute** capture per arm and mode; no stimulation or manual GC. Match foreground/background, notification, screen, heartbeat and network policy. One pair is descriptive and order-confounded; it cannot meet the five-independent-pair CPU confidence gate. A reverse-order/replicated campaign needs root's later scope decision, not automatic extra execution. |
| Files | Separate native-helper sidecar evidence is not app UI, SAF, transport or main-process performance. Actual app file qualification must later pair the same backend and owned fixture, bytes and destination policy; no extension of the collector is supplied here. |

Source paths above are under `app/src/main/java/dev/aicore/app/phone/`; names are
the stable anchors because root's checkout continues to advance. Proposed
workload IDs must be declared before capture; omitted IDs are **out of scope**,
not passes. The template deliberately contains no measurements or usable APK
identities. Remove deferred workloads from a particular bounded contract only
before collecting it, recording why; never remove a failing captured workload.

## Pairing and admission

1. Root first qualifies actual app startup/normal flow for each exact artifact.
   Archive public APK/test APK hashes, signer, mapping/source manifests, immutable
   build receipt and adaptation diff, plus the successful functional receipt.
   A build success or private-display click alone is not this precondition.
2. Preregister a workload contract and collector hash. Define one seed and
   fixture per homogeneous case, exact completion/state checks, clock mapping,
   public process/window inventory and expected sample counts. Scope v1 resource
   results to `main_process_only`; transport helpers and WebView renderer CPU/PSS
   remain unqualified unless separately measured in a later contract.
3. At the same physical device/display/actual floating bounds, alternate complete
   adjacent pairs: AB, BA, AB, BA… (or the reverse initial order). Each pair has
   exactly one baseline and candidate block. No overlapping runs or other work
   between pair arms. Report every timeout, startup crash, lost observation and
   interrupted pair; do not retry a bad arm alone or select the fastest runs.
4. Keep actual refresh/mode stable; record start/end plus mode-change callbacks
   and periodic metadata. Require Android thermal status NONE throughout and a
   preregistered **measured baseline temperature band**, identical for both arms.
   A battery-temperature band is a repeatability control, not a substitute for
   thermal status. Record cooling/wait intervals; do not infer them from silence.
5. Separate cold, warm, input type, permission, connectivity, display and window
   modes. A 120 Hz run cannot share a 60 Hz distribution. Renew the contract if
   layout or rendering mode changes. True cold/warm process identities include
   PID, UID and process birth; numeric PID alone is insufficient.
6. Capture all owned app/modal windows and record failed visibility/correctness
   checks. Frame callback drops, serialization loss, missing process coverage,
   absent presentation correlation and unpaired samples are insufficient
   evidence. Raw failures remain in the report even if their run is invalid.

## Supplied budgets and explicit statistical interpretation

These are the user's proposed qualification gates, **not measured passes**.
Let `T = 1000 / actual refresh Hz` milliseconds. Nearest-rank quantiles retain
all observed samples; no trimming/winsorizing or best-of-run selection.

| Gate | Rule implemented |
| --- | --- |
| Frame overrun | `TOTAL_DURATION - DEADLINE` from public FrameMetrics, in ms: candidate p95 ≤ 0, p99 ≤ T. At least 100 non-first-draw frames in each arm; full intended workload coverage is also required. First-draw records are retained/count-reported separately, not silently deleted; startup has its own gate. |
| Missed fraction | Fraction of recorded non-first-draw frames with positive overrun ≤ baseline fraction + **0.01** (one percentage point, not one percent relative). |
| Cold/warm startup | Candidate median minus baseline median ≤ `max(T, 0.05 × baseline median)`; 20 launches per arm for each case. |
| Interaction | Candidate p95 minus baseline p95 ≤ `max(2T, 0.10 × baseline p95)`; 100 events per arm for each action. |
| Feedback | Every candidate event's first **presented, state-verified** feedback ≤ two actual presentation opportunities after input. An OnDraw, posted callback or FrameMetrics duration alone cannot prove presentation. Require correlated compositor timeline evidence; otherwise insufficient. |
| CPU | Upper ≥95% confidence bound for the **population median paired CPU-ms/wall-second ratio** ≤ 1.10. This is an explicit proposed estimator, not a claim about mean or total system CPU. Independent paired blocks are the units. Exact binomial order-statistic bound requires at least five pairs: at n=5 its upper bound is the worst ratio, coverage 31/32. No normality assumption, no invented precision from polling ticks. Zero baseline CPU is insufficient; it is never divided by an epsilon. Independence/exchangeability still require operator evidence. |
| Retained/peak memory | Every corresponding pair's median last 20 PSS samples and **sampled** maximum PSS ≤ 110% of baseline. Fixed identical sampling cadence and scope. Aggregate diagnostics cannot conceal a bad pair. These are not continuous allocator high-water marks. Java/native heap and resource counts are retained alongside PSS. |
| 100-cycle plateau | Continuous numbered 1–100 settled cycles in the same main process for each arm. Compare medians of cycles 81–100 against 61–80; PSS rise in **both** arms must be within a preregistered baseline-noise allowance with a calibration receipt. FDs/threads/windows must not rise across those windows. No noise allowance is invented here: missing calibration is insufficient. Record all 100 points so step leaks/warmup can be reviewed. |
| Retired owners | Zero observed retired owners and callbacks at the settled checks in both arms, with explicit weak-reference/lifetime-observer evidence. Missing observer proof is insufficient even when counts are zero. Full heap dominator/leak analysis, owner-type coverage and OS resource inventory remain independent review obligations. |

Retained/peak comparisons and the plateau operationalization are deliberately
separate. A growing baseline cannot make an equally growing candidate a plateau.
Neither passing a median CPU bound nor passing a sampled plateau promises a
global upper limit, eliminates autocorrelation, or establishes full app readiness.
For five CPU pairs the interval is deliberately coarse. These results apply
only to the declared input/population, clock, process and capture mode.

## Public measurements, not a collector implementation

- Register `Window.addOnFrameMetricsAvailableListener` for each owned window.
  Copy the FrameMetrics object in the callback and defer serialization. Keep
  `dropCountSinceLastInvocation`; any positive count invalidates completeness.
  Retain total/deadline, intended and actual vsync timestamps, first-draw flag,
  window identity and (API 36+) frame-timeline vsync ID. Public metric definitions
  and copy/drop semantics: [FrameMetrics](https://developer.android.com/reference/android/view/FrameMetrics),
  [listener](https://developer.android.com/reference/android/view/Window.OnFrameMetricsAvailableListener).
  API <31 cannot supply DEADLINE; do not replace it silently with T.
- Use the app process's public `Process.getElapsedCpuTime()` snapshots at the
  matched block boundaries. Record PID/UID and `getStartUptimeMillis()` to reject
  restarted/recycled processes. CPU is cumulative milliseconds, not wall time
  or Java-thread CPU. Reference: [Process](https://developer.android.com/reference/android/os/Process).
- Obtain main-process PSS with `Debug.getMemoryInfo(Debug.MemoryInfo)` and
  `getTotalPss()` (KiB); record Java used heap and native allocated heap separately.
  Do not sum these overlapping measures into a fake total. Use fixed bounded
  off-main-thread cadence, archive observer overhead/calibration, and no forced
  GC during timed work. Reference: [Debug.MemoryInfo](https://developer.android.com/reference/android/os/Debug.MemoryInfo).
- Clock all run/event/frame comparisons in mapped monotonic nanoseconds
  (`System.nanoTime`); keep process birth in uptime milliseconds. Document any
  compositor clock conversion. Do not subtract elapsedRealtime from uptime
  across suspend. Retain raw timeline proof, with no credential/editor text,
  URLs, page contents, screenshots or unrelated process data.

No current runner is extended here. It admits only its existing classes, private
display and eight arguments. A future public-metric collector needs root's
separate owned implementation/admission/overhead qualification. The schema
describes what must be observed; flags in JSON are not substitutes for observing it.

## Read-only baseline compatibility findings

Exact source comparison performed against:

- Control baseline `f84da2f3a432728ebb53bb46bb119f8fff24e973`.
- Its unchanged `third_party/native-ui/source.json` pin:
  `2ad480784da8e6a7724d1081d09b28a095fd9783`.
- Candidate app checkpoint `0b6c7ca7624e9f074c4f70a0027b08bb329b3a60`, library
  `ad9bb92d7f57d9d3ceb8d018f4aef5db544169c6`. Final capture must use root's actual
  immutable build source/APK receipt, not assume these labels describe the APK.

The baseline pair is internally matched by its published source manifest; this
read-only review is **not compilation proof**. Keep the old library with the old
app: old `PhoneCommandTranscriptView.showCommandDialog` calls
`informationalSheet(..., NativeDialogEdge.fromTrigger(trigger), ...)`. The current
app uses the new semantic shared components and modal APIs. A new-library-only
pin swap would be a migration, not an equivalent baseline build adaptation.
Library `build.gradle` between 2ad and ad9 additionally introduces RecyclerView
1.4.0; preserve each arm's actual dependency graph and map it to its APK.

Required future adaptations, each as a reviewed/hash-bound diff in a separate
immutable baseline snapshot; **none were made here**:

1. `app/build.gradle.kts`: add only the release-derived isolated QA variant,
   distinct app/test IDs, non-debuggable minification/resource shrinking,
   profileable manifest overlay and opt-in test configuration. The old build has
   release/privateQa but no uiQa. Attach credential-free tunnel/native payload
   packaging to the QA variant; preserve SDK 37, build tools 37.0.0, NDK
   29.0.14206865, minSDK 28 and JVM 17. Do not route through privateQa/assets.
   Root Gradle/wrapper/properties and production manifest/ProGuard files showed
   no diff from f84 to the reviewed checkpoint; record actual toolchain hashes.
2. Match instrumentation overhead and release shrinking. Include the reviewed
   `qa-test-proguard-rules.pro` annotation rules and `qa-app-proguard-rules.pro`
   **three-method** `androidx.tracing.Trace` ABI keep from 0b6c7ca when using that
   AndroidX Test runner. A test APK that starts against one arm but crashes on the
   other is insufficient. Do not attach QA keep rules to production release.
3. The existing contract hardcodes `app.smallthingz.control.uiqa.cloud` and its
   test package. Baseline/coinstalled candidate IDs, runner allowlist/signature
   audits and manifest provider authorities must be reviewed together. The
   normal-flow resource names exist in baseline `values/strings.xml` and
   `strings_control_connection_setup.xml`; this does not prove baseline semantic
   nodes/focus or behavior pass the present driver. Keep driver differences
   explicit and equivalent. Do not backport production fixes to make it pass.
4. Package suffix alone does **not** isolate baseline networking. Baseline
   literals: `BridgeAvailabilityService.kt:397`, `PhoneActivity.kt:2108`,
   `PhoneMcpCheck.kt:13`, `PhoneTunnel.kt:188` refer to 127.0.0.1:8765/8766.
   `native/bridge/src/lifecycle.rs:134–135` binds those same ports. The CLI
   `main.rs` environment-port support does not configure the JNI listener.
   Candidate `PhoneRuntimeEndpoints`, `LocalPhoneBridge`, `PhoneBridgeNative`
   and native `lifecycle.rs` pass validated fixed loopback ports through an
   expanded JNI signature. An isolated old baseline therefore needs a narrow,
   symmetric endpoint adaptation spanning these callers **and JNI/native
   listener**, or a separately approved device arrangement with no collision.
   Do not mix a current JNI caller with an old .so, or substitute the current
   entire native backend unnoticed. This is a future reviewed adaptation, not
   authority to change native source or use production endpoints now.
5. Preserve source manifests, resolved dependencies, native/tunnel payload
   hashes, adaptation hashes, R8 maps, signing certificate and final public APK
   hashes for both arms. Identical collector policy does not require identical
   test APK bytes after target/package binding. Any runtime API/behavior patch
   beyond measurement/packaging/isolation becomes an explicitly named adapted
   baseline; root decides its validity before capture. No shared branch switch.

## Offline use

```sh
PYTHONDONTWRITEBYTECODE=1 python3 -m unittest discover \
  -s docs/qa/20261124-control-app/performance -p 'test_*.py' -v

python3 docs/qa/20261124-control-app/performance/analyze.py \
  /path/to/owned-capture.json --evidence-root /path/to/public-scrubbed-receipts \
  > /path/to/new-analysis.json
```

Input bytes are not modified. Keep their SHA-256, all raw receipts and failed
attempts. Use a distinct output path. No evidence root means unverified receipts
and insufficient qualification. Exit 0 means recorded scoped gates met **or
synthetic test logic passed** (inspect `data_kind`/`status`); 1 means an observed
failure; 2 means invalid/insufficient evidence. Never map exit 0 to a production,
physical-device, real-IME or council pass. Tests generate only explicitly
synthetic data in temporary directories under this sidecar and remove those
owned fixtures. See [FORMAT.md](FORMAT.md) for the exact wire contract.

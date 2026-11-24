# Physical retained-app workload v2

Pre-capture specification: `control-physical-workload-v2`, 2026-11-24.
Before any measurements, v2 adds a fixed active-only preset to separate repeated
active CPU sampling from the single descriptive idle capture per arm. It retains
the same whole test class and `control-physical-perf-v1` admission contract.
This executable scope supplements [README.md](README.md) and [FORMAT.md](FORMAT.md).
Their numerical gates and full qualification sample requirements remain unchanged.
No Android execution, successful normal flow, compilation, or performance pass is
asserted by this source change. Root alone builds and operates the physical phone.

## Executable scope and admission

Build the existing release-derived QA app/test pair with the **physical** runner
selection, following [PHYSICAL_QA.md](../PHYSICAL_QA.md). No production source,
new manifest entry, dependency, permission, IME selection, system setting,
shell identity adoption, global input, emulator, CPU cap, or overall watchdog
is introduced. `ime-smoke` / `control-physical-ime-v1` remains a separate exact
selection with its existing class. Performance requires API 36+ for public
frame timeline IDs and admits exactly the existing eight string arguments.
The only performance mode values are enum presets `perf-active` and `perf-record`.
There are no arbitrary durations, loop counts, filters, aliases or idle-only mode.

| Mode | Fixed work | Completion snapshot count |
| --- | --- | --- |
| `perf-active` | Instrumented launch/setup, all three 100-cycle active cases, return Home, cleanup/export | Exactly **301**: navigation cycle 0 + 100 returns, 100 edit, 100 theme. No idle run or idle snapshots. |
| `perf-record` | The identical active work, followed by the full ten-minute idle block | **302 + `idle_samples`**: the same 301, plus `idle.0` and each periodic idle sample. |

Both modes keep the existing focus gates, images, functional assertions, frame
minimums, failure preservation and recorder draining. Active mode records
`idle_scheduled=false`, `idle_status=not_scheduled`, `idle_completed=false`,
`idle_requested_ms=0`, `idle_samples=0`; this is no idle pass. Full mode records
600,000 ms and must complete its actual idle block. The mode is bound in admission
receipts, `workload.json` and `perf_capture_finished`; retain it when grouping data.

## Fixed campaign and independent sample units

Declare these cohorts **before capture**, without later selecting favorable runs:

1. **Five independent paired active captures**, each selecting `perf-active` in
   both arms: ten invocations, pair order **AB, BA, AB, BA, AB** (A baseline,
   B candidate). Each invocation runs 100 navigation, 100 edit and 100 theme
   cycles: per arm, 500 cycles **per case** and 1,505 memory snapshots. Preserve
   case-specific distributions and process/window identity. These are five
   paired CPU observations per active block, not 500 independent CPU pairs or
   fifteen independent pairs obtained by pooling correlated cases.
2. **One full `perf-record` capture per arm**, order **AB**, supplies one continuous
   ten-minute UI-idle record each: twenty idle minutes total. Its mandatory
   active prefixes remain archived, with their functional/failure results, as a
   separately named full-mode cohort. They are not added to or substituted for
   the five active-mode pairs. This separation is declared here, not a post-hoc
   data filter. The single idle pair is descriptive/order-confounded and cannot
   satisfy the five-independent-pair CPU confidence gate.

Apply the existing CPU upper ≥95% confidence-bound ratio ≤1.10 budget separately
to each matched active block's main-process CPU-ms/wall-second observations. At
five independent pairs the predeclared exact-binomial bound is the worst paired
ratio (coverage 31/32). Independence, equal actual work, duration/configuration/
refresh/thermal matching, positive baseline CPU and observer calibration remain
required; sample count alone is not acceptance. Never pad with idle to lower the
CPU rate. Preserve failed/incomplete attempts and their intended pair assignments;
record any planned replacement separately rather than silently dropping failures.
This fixed-work active campaign does not become the separate five × 20-second
controlled steady-render campaign, connected-idle qualification, or a full-app pass.

Root must establish completed onboarding, ordinary Home, ChatGPT selected,
empty QA Tunnel ID/key, no draft, no active session UI, hidden IME, and the
existing notification admission. The test fails instead of repairing that state.
Every action rechecks the current focused, attached, shown owned Activity/control
on display 0 and the absence of additional visible app-process windows. It never
sends input while unfocused. Focus loss fails the capture; it does not bring the
task forward or dismiss external UI. Own lifecycle diagnostics contain only
the last 32 lifecycle callbacks and current owned-window state. Poincare's UI
driver can call `runner.ownLifecycleDiagnostics()` **on main**, then publish
the returned Bundle off main; no external task inspection is involved.

| Block | Fixed work in both modes except where stated | Evidence / boundary |
| --- | --- | --- |
| `instrumentation-launch` | One Activity launch in an already existing instrumented process | Begin before `startActivitySync`; listener attached after app `onCreate`, before decor attachment. Ends at focused Home semantics. This is neither cold process launch nor presented Home. |
| Fixture setup | Open Settings, admit both empty editors, no Undo, disabled Apply; return Home | Separate setup intervals, excluded from homogeneous distributions. |
| `navigation-100` | 100 Home → Settings → Home round trips, with 250 ms settling after each | Two separately named action/draw-state markers per cycle; PSS/heap snapshot at Home cycle 0 and every return 1–100. |
| `settings-edit-100` | 100 cycles of local public set-text on the two actual editors, then actual Undo | Fixed synthetic literals only, exact in-process equality, actionable draft, empty editors/no Undo/disabled Apply after Undo. No Apply, credential persistence, editor focus request, or IME typing claim. |
| `theme-draft-100` | 100 alternative theme selections and actual Undo | Real theme selector's selected semantics and Apply enabled, then original selection/empty Settings restored. Draft changes only: no applied appearance/recreation. |
| `return-home` | Actual Settings back action after all active cases | Common setup boundary; neither idle nor an extra active sample. |
| `idle-no-session-ui-10min` | **`perf-record` only:** 600,000 ms foreground Home, snapshots approximately every 5,000 ms | Public no-session **UI** semantics, focus and unchanged IME selection checked. No claim that transport is disconnected or that all sockets are absent. No wake lock or forced rendering. |

Each edit/theme cycle also has 250 ms settling, environment metadata and a PSS
snapshot. `action` timestamps precede the actual owned public accessibility
action. `draw_state` follows a real app `OnDraw` callback and a posted semantic
state check. No forced invalidate is used. The posted check can observe a newer
state than the preceding draw: **this is a logical draw/state upper-bound proxy,
not proof that those pixels were presented**. Scrolling to reveal an owned
control occurs before that action marker, but remains inside the block CPU/frame
interval. Separate events by label/direction; do not pool unrelated operations.
Individual UI conditions have 15-second synchronization bounds, not performance
budgets or an overall run limit. Ten minutes is the idle workload length.

The complete workload requires all 300 cycles, ended runs, the exact mode-specific
completed snapshot count above, one attached/detached recorder Window, joined
recorder workers, no recorder loss/errors and at least 100 actual frame records
in **each** of navigation/edit/theme blocks. A missing frame sample is never
replaced with a fabricated 16.7 ms frame. Optional PNG failure is recorded as
`unavailable`; it does not relax the functional/recorder checks.

## Measurement and collector assessment

The unchanged [collector](COLLECTOR.md) copies all 15 public FrameMetrics slots,
including deadline and timeline ID, on its dedicated callback worker; records
platform drops and queue losses; attributes delayed callbacks by intended-vsync
time; samples main-process CPU/PSS/heaps; and removes listeners, joins/drains its
two workers and syncs files before close. Source inspection found these mechanisms
appropriate for this single retained Window. Runtime completeness still requires
the actual summary and raw records, including supported nonnegative metric values.

Known limits are material:

- `startActivitySync` runs after instrumentation/process startup. `onCreate` CPU
  is within the launch interval, but there is no recorder before OS process birth.
- Attach rejects already-attached decor. Applied-theme recreation with a preserved
  Window requires a separately reviewed retained-token/lifecycle design. Both modes assert
  the same Activity/decor throughout; it cannot qualify retired-Activity leaks.
- Callback draining is not a compositor fence. FrameMetrics does not prove
  presentation, input-to-photon latency or the two-presentation-opportunity gate.
- CPU includes recorder, state traversal, metadata and PSS sampling overhead.
  Snapshot timestamps bracket the actual sample, not just its request. PSS peaks
  are **sampled** peaks; no forced GC is used. A bounded metadata list grows during
  capture and the runner intentionally retains its one Activity. Pair identical
  instrumentation and perform observer/noise calibration before plateau inference.
- Optional Home/Settings PNGs use `PixelCopy.request(actualWindow, ...)` after
  fixture admission and outside measured intervals. One bitmap at a time, maximum
  8 million pixels, is recycled after callback and off-main PNG serialization.
  These are app-window images, never whole-display screenshots. Their allocations
  may influence subsequent natural GC; keep the same image policy in both arms.
- Window bounds/decor dimensions/insets, density/font/locale, multi-window flag,
  display mode/reported Hz, power-save/interactive state and public thermal status
  are sampled, with display/thermal change listeners. These cannot prove per-frame
  panel refresh, temperature in Celsius or specifically floating vs split-screen
  mode. No `320×720` private fixture is admitted as physical performance evidence.

`records.jsonl` and `summary.json` retain `control-perf-raw-v1` semantics.
`workload.json` binds verified APK hashes, operator source labels, version,
completed counts, environment history, optional image outcomes and failures.
No editor values/trees enter JSON. PNGs necessarily contain actual QA app UI.
The main-process PID/UID/birth/clock mappings are in the raw header/summary.
Window/run IDs and `System.nanoTime` markers connect the records. Detailed late
export failures are in `perf_capture_finished`, after the immutable proof file.

Each invocation supplies one instrumented launch, homogeneous interactions,
retained navigation memory samples and, in full mode only, UI-idle data. It does **not** supply 20 cold + 20
warm ready-Home presentations, 5 × 20 s controlled steady blocks, 100 Activity
lifecycle retirements, connected idle, actual IME input, or a baseline pair.
The offline analyzer's full schema must not be satisfied by inventing those
proofs. Conversion remains explicit; unsupported fields remain insufficient.

## Supplemental cold launch metric, declared before capture

Operational metric for this version: **external Android cold Activity TTID**,
separate from instrumented launch and ready-Home presentation. Root may run 20
paired A/B captures, adjacent pairs alternating AB/BA, using only each exact
audited QA package/component:

```sh
am force-stop app.smallthingz.control.uiqa.cloud
am start -W -n app.smallthingz.control.uiqa.cloud/dev.aicore.app.phone.PhoneActivity
```

Record unedited output, status/component, launch-state when available, PID/birth
before/after, APK/source identities, actual mode/dimensions/Hz/thermal metadata,
and independently bound `Displayed` timing if available. Reject a reused process,
wrong component, timeout/error, unmatched configuration or missing identity.
`TotalTime`/matched `Displayed` are Android launch-to-initial-display TTID metrics;
`WaitTime` and `ThisTime` are retained separately, never substituted. These do not
establish asynchronously loaded Home readiness, fully drawn state or presentation
of the ready Home. No production `reportFullyDrawn` change is made.

Apply the already declared startup median regression gate to this explicitly
named **supplemental TTID** comparison: candidate increase ≤ max(T, 5% baseline),
T = 1000 / actual Hz. It does not discharge the outstanding ready-Home presentation
gate. Keep each metric's raw distribution distinct; do not feed TTID into an
analyzer field requiring ready-Home proof. Repeat instrumented workloads as whole
matched A/B runs, not as supposedly independent CPU pairs from correlated loops.
All other predeclared frame/interaction/CPU/memory gates remain as documented.

The decisive next presentation capture is root-owned physical FrameTimeline /
compositor evidence joined by the collector's public vsync IDs and monotonic
clock mapping to a semantically identified ready-Home/action frame. A public
semantic check, PixelCopy success, Choreographer callback or `Displayed` message
alone cannot identify that frame's actual presentation. Record any unavailable
trace/link as insufficient; do not manufacture a `presented_at` timestamp.

## Root invocation and exact retrieval

Freeze/build/audit the app and test source snapshots first, including the
physical manifest component and shared ABI. Use actual installed artifact hashes
and full source/library revisions. Preserve the complete command output to a
root-owned receipt file; truncated tool display is not the receipt.

```sh
am instrument -w -r \
  -e class dev.aicore.app.phone.qa.ControlPhysicalPerfTest \
  -e controlqa_mode perf-active \
  -e controlqa_contract control-physical-perf-v1 \
  -e controlqa_app_sha256 "$qa_app_sha256" \
  -e controlqa_test_sha256 "$qa_test_sha256" \
  -e controlqa_source_revision "$qa_source_commit" \
  -e controlqa_library_revision "$qa_library_commit" \
  -e disableAnalytics true \
  app.smallthingz.control.uiqa.cloud.test/dev.aicore.app.phone.qa.ControlPhysicalRunner
```

Use the command above for each of the five active pairs. For the separate full
capture per arm, change **only** `-e controlqa_mode perf-active` to
`-e controlqa_mode perf-record` (plus each artifact's actual audited identity).
No argument changes the fixed duration or case counts. The class contains one
small enum/admission/snapshot-accounting regression test plus one actual workload
test; both execute under the same whole-class selection. The regression rejects
unknown/aliased/filter modes, negative counts and any idle sample in active mode,
and checks the 301/302/422 boundary examples without fabricating runtime samples.
It is source-only until root compiles and executes the Android tests.

`perf_output_created` gives the exact unique app-private directory:
`<QA noBackupFilesDir>/control-perf-<UUID>/`. No `run-as` availability is assumed
for this non-debuggable target. After measured work/cleanup/draining, the test
exports only constant owned filenames `records.jsonl`, `summary.json`,
`workload.json`, and optional `home.png`, `settings.png` through public
instrumentation status. `perf_file_begin` binds raw bytes/SHA-256, successive
`perf_file_chunk` receipts carry numbered ≤8192-byte gzip chunks as Base64, and
`perf_file_end` binds compressed size/hash/count and raw hash. Files stay private;
there is no external destination write or deletion. Partial files/results remain
available when the workload fails. Process death may prevent export; missing
completion is insufficient, not a pass or permission to broaden file access.

After root retrieves the complete text receipt:

```sh
python3 docs/qa/20261124-control-app/performance/retrieve.py \
  /owned/physical-perf-instrument.txt /owned/extracted-parent
```

This creates a fresh 0700 child directory, prints its exact path, verifies
sequential chunks and both hashes/lengths, and writes decoded files, gzip copies
and `retrieval.json`. It rejects mixed sessions, unknown/traversal filenames,
missing/duplicate/reordered chunks, oversized expansion and truncated receipts.
It never cleans up failed evidence. Exit 0 means transport integrity plus the
test's own workload-complete receipt, **not performance acceptance**. Also require
the final JUnit `OK (2 tests)`, `physical_cleanup_complete=true`, unchanged IME
receipt and one owned Activity. Inspect actual PNGs where `pictures[].status`
is `copied`; an unavailable/partial image is no visual pass.

No converter should suppress partial failures, change budgets after observing
data, or infer physical/IME/full-app acceptance from this diagnostic workload.

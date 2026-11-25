# Ordinary b13 navigation: measured comparison with 903

Two retained queries were run once each against the new completed trace; both
exited 0. Settings pre-frame main-thread execution is lower in these two b13
observations. The frame outcome remains mixed, and this is not a performance
pass or an isolated marker-patch effect.

| Metric, milliseconds | 903 Settings 1 / 2 | b13 Settings 1 / 2 |
| --- | ---: | ---: |
| Navigation handler | 24.188 / 10.295 | 7.258 / 7.286 |
| Handler start to first following doFrame | 52.020 / 22.678 | 11.933 / 14.939 |
| Main Running in that interval | 48.430 / 20.943 | 10.978 / 13.875 |
| Main runnable delay, R + R+ | 2.944 / 1.735 | 0.955 / 1.064 |
| Post-handler gap | 27.832 / 12.382 | 4.675 / 7.653 |
| First doFrame | 13.492 / 9.397 | 9.817 / 6.749 |
| First measure + layout | 1.292 / 0.546 | 1.479 / 0.493 |
| First main draw | 8.102 / 7.225 | 6.976 / 4.855 |

Back handler-to-frame time is 10.668 / 8.558 ms on b13 versus 8.122 / 7.558 ms
on 903. Main Running there is 7.682 / 7.999 ms versus 7.674 / 7.104 ms.
The first b13 Back doFrame is 10.237 ms; the second is 3.646 ms. Both trials
remain in [the exact comparison](evidence/comparison-brief.json), including
the worse first Back frame.

The residual Settings path spans both threads. The first RenderThread
DrawFrames slices take 15.610 / 14.015 ms, including 13.484 / 11.403 ms Running.
Inclusive `flush commands` slices occupy 7.418 / 6.948 ms; they are not GPU
execution measurements and must not be added to their parent Drawing slices.
The main post-handler gaps still contain 4.140 / 7.101 ms Running without Java
method attribution. This does not support another speculative layout patch.

All **69 actual app frames have a unique exact expected match** using app UPID,
exact layer name and surface token. All 69 fall in the four declared windows;
none was dropped or selected away. FrameTimeline reports three `App Deadline
Missed`, one `Prediction Error, App Deadline Missed`, and 65 `Buffer Stuffing`.
All 65 buffer-stuffing rows also say `On time finish=1`; all 69 say `Late
Present`. Thus these are not 69 independent over-budget app executions. The
old Back intervals had 56 no-jank rows; b13's have two deadline-miss rows and
54 buffer-stuffing rows. Preserve this difference without calling it a proven
regression from a four-input, sequential comparison. Actual-surface end minus
expected end is retained separately; it is not the old observer's frame metric.

The exact new layer is
`TX - app.smallthingz.control.uiqa.cloud/dev.aicore.app.phone.PhoneActivity#170738`.
This is a trace app-process layer identity, not independent Android-window to
layer-generation proof. All [frame rows](evidence/app-frame-rows.json.gz) and
[selected residual rows](evidence/residual-rows.json.gz) are retained.

## Inputs and comparability

- Target b13 SHA `b13e227f40b9fca124e17b5cf75cc3f5b07f3b436c86fde669db2827186401f4`,
  source `e99027b893339fa7bf0bca0d1e8f4221b2294be9`, library
  `a0e6cc74e6a5b16e4a4717e614d08aadab02ba88`. This is the **whole combined
  marker plus Undo-footer change** versus 903/bd555; c93 was never installed.
- Trace `b13-normal-trace-01/export/trace.pftrace`, 3,645,145 bytes,
  SHA `f5d923395dd968bc2c69e8209847e8a178af58745acb38b9378ad33b058a2066`.
- App PID31364/UID11519/birth93133925 ticks and SF1068/UID1000/birth2128,
  CLK_TCK100, agree before/after and with imported UPIDs82/88. Main UTID193,
  RenderThread UTID233 are fresh bindings. BOOTTIME6 is explicit; machine IDs
  are null and boot identity is external receipt provenance.
- Imported config semantics match 903 after excluding session name and trace
  UUID fields. Four input commands, 500ms quiet periods, geometry
  1000x1600/421/r0/display0 and absence of inter-input APK hashing match.
  Config source SHA `5c9860fe241acecd0bc739712ffdeb1499e0044cb4e2a58a2a11d867fc4edc73`.
- Initial readiness false, later readiness true and confirmed tracing restore
  are preserved. Root reports all four images show the expected readable page.
  Owned-task cleanup is separately held before input on foreign Email
  instrumentation; this analysis makes no cleanup-complete claim.

See [comparison context](evidence/comparison-context.json) for exact receipt
hashes. The queries intentionally select the app and SF, not an inventory of
foreign processes. They cannot prove absence of Email or other load during
capture. Root reports the foreign-instrumentation cleanup hold occurred after
the four inputs/export. No continuous isolation claim follows.

## Limits and next action

Main state coverage is complete in all four handler-to-frame intervals.
RenderThread window coverage is incomplete by 53.787 ms in Settings1 and
83.199 ms in Back2; these remain unknown, not sleeping or zero CPU. The same
`config_write_into_file_no_flush=1` and `config_write_into_file_discard=1`
error/data-loss warnings remain. Other queried runtime loss counters are zero;
that does not establish complete capture. Inclusive slices overlap. Input
brackets retain 10ms uptime uncertainty and the declared 500ms analysis
extension; first-following-frame association remains temporal.

**Next action:** one separate, short ordinary-input Java sampling diagnostic on
unchanged b13 to name the remaining main-thread handler/post-handler work,
using the [existing shell profiler and decoder](SAMPLING_NEXT.md). Do not make
another product patch from these traces alone. Keep native RenderThread
flush/drawing cost a separate unresolved observation; Java sampling cannot
explain it by itself. Sampling is attribution evidence, not a timing pass.
Neither this next step nor this archive authorizes a device action by this agent.

The archive preserves raw selected rows in compressed summaries and binds the
full trace and full query output left on RD. No old trace query, device action,
workload rerun, test suite, build or acceptance-gate change occurred.

# b4 ordinary navigation: faster Settings start, slower Back handlers

The retained two-query method identifies mixed behavior, not a performance pass. The next useful attribution step is the already prepared userspace sampling capture on unchanged b4, covering the main thread and RenderThread. Do not select another product patch from slice labels alone.

The complete analysis is under `B/b4-planck-normal-navigation-diagnostic-01/planck-raw-analysis-01`, where `B=/mnt/downloads/dev/ai/control/.worktree/e4c20fb-final-rd/.tmp/usb-qa-e4-20261124`.

## Actual observations

Each cell is first/second visit, milliseconds. These are two observations per direction, not a controlled or statistically qualified comparison.

| Interval | Retained b13/e990/a0 | Actual b4/d3 |
|---|---:|---:|
| Settings input handler wall | 7.258 / 7.286 | 6.677 / 6.347 |
| Settings handler start to first doFrame | 11.933 / 14.939 | 6.860 / 10.782 |
| Settings first doFrame wall | 9.817 / 6.749 | 8.152 / 7.228 |
| Settings first measure + layout wall | 1.479 / 0.493 | 1.147 / 1.102 |
| Settings first draw-VRI wall | 6.976 / 4.855 | 5.957 / 5.160 |
| Settings first surface end minus expected end | 20.725 / 20.444 | 11.841 / 16.894 |
| Back input handler wall | 8.344 / 8.473 | 19.504 / 20.077 |
| Back handler CPU Running | 7.335 / 7.915 | 18.277 / 18.910 |
| Back handler start to first doFrame | 10.668 / 8.558 | 19.673 / 20.228 |
| Back first doFrame wall | 10.237 / 3.646 | 12.314 / 7.787 |
| Back first measure + layout wall | 0.516 / 0.198 | 0.469 / 0.453 |
| Back first draw-VRI wall | 6.409 / 2.320 | 7.542 / 4.688 |
| Back first surface end minus expected end | 5.209 / 3.195 | 22.440 / 9.908 |

The Back handler increase is mostly observed main-thread Running time, with 1.226/1.168 ms runnable-preempted (R+) and no observed sleep in those handler intervals. Its inclusive `NativePreImeInputStage` spans are 19.224/19.804 ms, containing 17.997/18.637 ms Running. Only tiny scheduleVsync/transaction markers are nested beneath them; this trace does not resolve the actual callee. The word Native in the stage label does not prove a native library, IME, or product function caused the cost. Java callbacks can be hidden inside an inclusive native/framework boundary.

Settings has 6.402/9.780 ms Running between handler start and first doFrame; the remaining runnable time is 0.458/1.003 ms. The first doFrames have 6.919/5.955 ms Running, 1.146/1.187 ms sleeping, and 0.088/0.085 ms runnable. For Back the first doFrames contain 10.660/6.830 ms Running, 1.454/0.546 ms sleeping, and 0.201/0.411 ms runnable. Measure/layout remains a small part of the initial traversal, while recording/draw is materially larger; nested spans must not be summed as independent work.

RenderThread is also doing CPU work. Its first Settings DrawFrames spans are 11.385/12.898 ms wall, including 8.997/10.310 ms Running and 1.009/1.022 ms uninterruptible sleep. Across the declared Back analysis windows, RenderThread has 120.119/127.874 ms Running across 28 surface frames each (b13: 131.478/134.514 ms). Those window totals are not the initial-frame cost or a GPU duration. Later second-Settings dequeueBuffer spans include 5.166/7.062/8.400 ms sleeping; retain these separately from CPU work. Main-thread draw, RenderThread flush, and GPU execution are not interchangeable measures.

## Decision and limits

Use the existing root-owned native sampling preparation, if its fresh capability/ownership checks succeed, on unchanged b4 with the same two Settings/Back cycles. Prioritize main-thread call stacks during Back and RenderThread call stacks during draw/flush. Record actual sample loss, unwind failures and exact matching ELF build IDs; unresolved Java/native frames remain unknown. This is the smallest next attribution step, not a request to repeat the full 100-cycle workload or to install another candidate first. No capture was performed by this analysis.

All four first surface frames have positive expected-end overrun. All 70 actual app frames, 70 expected matches, duplicate argument rows and all selected raw scheduler/slice rows are retained. There are no app frames outside the four declared windows and no unfinished selected slices. There is no claim that all 70 are jank-free. The original full-workload failures remain unchanged.

The first Settings RenderThread window has 57.137 ms uncovered state time; the second Back window has 103.131 ms. Those gaps remain unknown, not converted to sleeping or Running. Main-window and selected critical-span state coverage is complete in the retained rows. Configuration diagnostics `config_write_into_file_no_flush=1` and `config_write_into_file_discard=1` remain explicit. Other selected runtime loss/error counters are zero; this is not proof of complete capture.

This compares whole b4/source b4d1fae/library d3 against b13/source e990/library a0. It does not isolate the hidden-controller guard, segmented-spacing change, or any other single patch. Two visits and different run times are insufficient for a causal speedup/regression verdict. No foreign-process isolation or CPU-frequency equivalence was established by these two query shapes.

## Identity, method and execution

Trace SHA256 `1ad105ec94d7bb85277158f69e4614c3ee030344fa08b91248a0f66d0afc87cc`, 3,851,897 bytes. Target APK `1037856f948024f5040f8ac4d6b29741d91a9a0f9b23a49bfbf747bd7a55d2c8`, source `b4d1fae436b01b18ee74a29929b34837977dbbaa`, library `d3aced695a49d193f32edfb9abb21236c5147bfc`.

Before/after process receipts are equal: app PID29617/UID11519/start93743229 ticks; SurfaceFlinger PID1068/UID1000/start2128 ticks, CLK_TCK100. Fresh trace UPIDs are app60/SF101; main UTID111/TID29617 and RenderThread UTID332/TID29634. Process starts in the trace exactly match receipt ticks converted to nanoseconds. Clock6 is explicitly BOOTTIME. Machine ID is null; boot provenance is the retained external receipt, not a trace boot-ID assertion. The app FrameTimeline layer is `TX - app.smallthingz.control.uiqa.cloud/dev.aicore.app.phone.PhoneActivity#172057`; no substring ownership or independent layer-generation proof is inferred.

The exact retained v49 processor hash is `6af6f87e6521eec186e74c68c0c6eeeeb557556e368d0e4f563be5ce5d9d936b`. Query1 and query2 each ran once and exited0. Their shape matches the b13 queries with only fresh PID/UPID literals. The metric functions val/key/states/desc are unchanged. Actual row pairs are (14,94), (2888,2936), (11959,12014), (15592,15634); all other input delivery and frame rows are preserved. Temporal following-frame selection is not an input-to-surface causal token claim.

Input intervals retain /proc/uptime 10 ms truncation and the existing +10 ms upper uncertainty and +500 ms analytical extension. Main-thread and RenderThread scheduler clipping uses the unchanged method; none of these is an exact visual-completion latency. Config is semantically identical to b13 apart from comment/session name. All four root-reviewed saved images are expected Settings/Home; root visual receipt SHA `b53944fa1bc15557bef2d09befc96e816f50143c86c4bd6c4079f09a9356ccac` is preserved, without changing historical pending flags.

Query2's processor succeeded, then Python's default CSV field limit rejected its large payload. The same retained CSV was decoded with a larger field-size setting; the processor was not rerun, no rows were dropped, and the original failure is preserved. Packaging verification does not rerun the processor or old comparisons.

## Artifacts

- [Decision numbers](evidence/decision-brief.json)
- [Whole-candidate comparison](evidence/comparison-context.json)
- [Exact source/method reuse](evidence/method-reuse.json), [source delta](evidence/summary-source.diff)
- [Input identity and config binding](evidence/input-binding.json), [input records](evidence/inputs.json)
- [Full selected rows, lossless gzip](evidence/02-rows.json.gz), [summary](evidence/summary.json.gz), [all app frames](evidence/app-frame-rows.json.gz), [residual rows](evidence/residual-rows.json.gz)
- [Archive manifest](archive-manifest.json)

Raw trace, screenshots, full CSV and private runtime context remain at their original RD paths. Acceptance is false.

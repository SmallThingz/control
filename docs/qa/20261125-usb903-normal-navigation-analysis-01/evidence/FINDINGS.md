# Ordinary903 navigation trace: first findings

The two Settings openings show substantial **main-thread CPU work before the first frame**, with much smaller measure/layout cost. Both Back sequences are lighter. This narrows the investigation; it does not identify a Java method or establish a performance pass.

| Input | Handler → first doFrame start | Main running | Runnable (R + R+) | Sleeping | First doFrame | Measure + layout | Draw |
|---|---:|---:|---:|---:|---:|---:|---:|
| Settings 1 | 52.020 ms | 48.430 ms | 2.944 ms | 0.646 ms | 13.492 ms | 1.292 ms | 8.102 ms |
| Back 1 | 8.122 ms | 7.674 ms | 0.448 ms | 0 | 3.699 ms | 0.177 ms | 2.257 ms |
| Settings 2 | 22.678 ms | 20.943 ms | 1.735 ms | 0 | 9.397 ms | 0.546 ms | 7.225 ms |
| Back 2 | 7.558 ms | 7.104 ms | 0.454 ms | 0 | 4.529 ms | 0.195 ms | 2.995 ms |

These critical intervals have complete imported thread-state coverage. Settings handlers themselves take 24.188 / 10.295 ms; the following 27.832 / 12.382 ms gaps contain 25.621 / 11.311 ms of main-thread execution with almost no named slices. Back's corresponding gaps are 0.073 / 0.075 ms. Therefore lengthy main-thread descheduling or blocked I/O does not explain the dominant pre-frame delay in these four observations. Main-thread sleeping outside these intervals is normal idle time, not automatically harmful blocking.

Initial Settings frames start 46.296 / 14.683 ms after their exact expected starts. All 69 actual app FrameTimeline rows have a single exact expected match by app UPID, layer name and surface token. Settings accounts for 13 rows: 2 App Deadline Missed, 10 Buffer Stuffing, 1 SurfaceFlinger Scheduling. Back accounts for 56 rows, all Jank type=None. These are producer labels, not a replacement for existing acceptance gates.

First-frame RenderThread DrawFrames takes 10.082 / 9.698 ms for Settings and 4.295 / 5.266 ms for Back. Full input-bracket-plus-500ms state distributions are in brief.json. RenderThread has 49.479 / 95.192 ms uncovered at the first/last analysis-window edges; those intervals remain unknown rather than being filled with sleep. All 6,972 selected slices, 1,596 argument rows and 1,253 thread-state rows remain on RD.

## Source implication, not method attribution

Exact bd555 PhoneActivity.kt:
- showScreen, lines 502–535, refreshes Settings, starts readTunnelInputs and synchronously calls render.
- readTunnelInputs, lines 1256–1287, performs storage reads on its worker, then posts restoration and render() to the main handler.
- render, lines 1699 onward, binds Settings and also Home-related capability/target controls; renderTunnelSettings is lines 1522–1540.

These are concrete candidates for the observed pre-frame CPU work, including the unnamed post-handler interval. gfx/view tracing contains no private Java method or handler-callback attribution, so it cannot assign the observed duration to a specific render, provider lookup, ContextImpl path or the marker optimization. Do not add another patch from this trace alone. Compare the already-building marker-only candidate using the same ordinary-input method before claiming benefit.

## Exact evidence and limits

- Trace: 21b6e6be204524b98581477cdb994bb39e13776e5e16bfe274bf0bdc46ff44e8, 4,191,465 bytes.
- Processor v49: 6af6f87e6521eec186e74c68c0c6eeeeb557556e368d0e4f563be5ce5d9d936b. Two bounded query calls, both terminal 0; no capture retry or new capture.
- Target: 903efdfcfa1a6ef4c01ab0a161da31dfe3c228f211e714021a72945a17bfe51f, source bd555487b3c746c65006b606fe1dab2ac7197977, library a0. The marker patch is not in this APK.
- Imported app UPID105/PID19222/UID11519/start928505270000000ns matches root's external birth receipt. SF UPID106/PID1068/UID1000/start21280000000ns also matches. Trace clock is BOOTTIME6; machine IDs are null. Boot identity and window ownership rely on root's external records, not a trace boot-ID/window-generation field.
- Four /proc/uptime input brackets have 10ms granularity. The declared analysis windows extend the upper bound by 500ms. Input-to-following-frame association is temporal, not a causal input-token join.
- No nonzero runtime loss counters were observed in the retained error/loss selection. However config_write_into_file_no_flush=1 (error) and config_write_into_file_discard=1 (data_loss) remain explicitly present. Final-flush metadata exists; these configuration flags are not erased or recast as a complete-trace guarantee.
- The first host CSV decode exceeded Python's default field limit after processor exit0. Original failure is retained; the saved CSV was parsed with a larger host field limit, without rerunning the processor.
- Existing903/06 instrumented p95 failures remain unchanged. Four ordinary inputs, no baseline, no causal improvement or performance acceptance.

RD evidence directory:
/mnt/downloads/dev/ai/control/.worktree/e4c20fb-final-rd/.tmp/usb-qa-e4-20261124/normal-navigation-diagnostic-01/planck-raw-analysis-01

summary.json SHA256 0283728abe4a14202fd9540eadeb12d2e2898b12ee2cf6e461ea7b4e23af8ad6
app-frame-rows.json SHA256 11783129e7ce32be5093d94ed2b4de3bd26974c85fd44183d5a039b805503325

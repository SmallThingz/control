# USB CPU hot-path capture alongside the unchanged workload

This is the pre-execution plan. The subsequent capture **failed policy
preservation** and lost samples; see the [actual follow-up and report plan](usb-cpu-profile-followup.md).
Its restoration receipt does not convert that failure into a pass.

2026-11-24, source review and prospective configuration only. Root owns execution;
Boole owns frame/clock correlation. No duplicate capture driver is introduced.
Root's first untraced candidate run stays separate. This later diagnostic uses
the unchanged full **100 × 3** workload and driver
`d52cda78d8513d259644dc0441ba268a9bfef6053bb2d84163a96b5e5027ea6f`
(`.tmp/control-usb-physical/run_active_diagnostic.py`) in fresh
`B/active-profile-cpu-01`. Fifteen seconds bounds the profiler alone, never the
instrumentation, test, phase wait or workload. No watchdog, retry, source change,
fake frame, shorter workload or campaign acceptance is introduced.

Root reports actual simpleperf record/report help available, while Perfetto's
query failed to connect to `traced_consumer`. This plan needs no tracing daemon.
USB root UID0 is coordinator-verified. The profile targets exact installed QA
f233/e4/e17, expected UID11519, with existing observer/helper/candidate pins and
1000×1600 / 421dpi / rotation0 / display0 geometry unchanged.

## One separately submitted capture

After the actual raw `physical_float_before_visible` phase is complete, root
uses a separate pinned USB channel; no new host monitor is needed. Reobserve the
exact QA package/APK hash and a **single** package PID. Bracket admission with
matching boot, PID, all UID fields, exact NUL-delimited command line and proc
start-ticks. Reject ambiguity, disappearance, drift or protected PID21768 before
any targeted read. The guard narrows the numeric-PID race; it is not an atomic
pidfd attachment. If subsequent identity differs, retain an inconclusive profile.

Use a newly owned root-only 0700 output directory, umask077 and an absent output
file; record the intended dispatch privately before starting once. The command
below is a review template, not a submitted command. `PID` and `NEW_PRIVATE_DIR`
must come from that actual admission and new directory, not old receipts.

```text
/system/bin/simpleperf record -p PID
  -f 400 -e cpu-cycles:u --call-graph dwarf,8192
  -m 8 --cpu-percent 25 --duration 15
  --no-dump-kernel-symbols --no-cut-samples --no-callchain-joiner
  -o NEW_PRIVATE_DIR/perf.data
```

Pass separate argv values. **`-f 400` precedes `-e`** because event options are
ordered. No `-a`, off-CPU trace, kernel event, tracepoint, app relaunch, compile,
property command or workload command is appended. PID targeting includes the
process's threads and normal inheritance; attribute samples by actual PID/TID
rather than assuming every captured chain belongs to the UI thread.

## Source-supported policy admission

The coordinator reported these current values; reread at dispatch and after
recording, retaining raw receipts. A mismatch is a changed-policy observation,
not permission to silently change or restore another owner's state.

| Input | Reported value | Reviewed consequence |
| --- | --- | --- |
| `perf_event_paranoid` | −1 | Root's initial check returns without rewriting it. |
| `perf_event_max_sample_rate` | 100000 | Exceeds the internal **4000** floor, even though this event requests 400Hz. |
| `perf_cpu_time_max_percent` | 25 | Matches explicit `--cpu-percent 25`. |
| `perf_event_mlock_kb` | 516 KiB | Exceeds the source's 8 × (8+1) × 4 = **288 KiB** request. |
| Configured CPU count | 8 | Used in that allocation calculation; do not substitute only online CPUs. |

Android 16 accepts power-of-two `-m 8` and aligned `dwarf,8192`. For these observed
inputs, `AdjustPerfEventLimit` does not enter its sysctl/property-write paths;
`CheckPerfEventLimit` also returns without changing paranoid or perf hardening.
The open-file-limit adjustment is local to the recorder process. This reviews
AOSP behavior, not the OEM executable's complete implementation. Actual policy
and preservation observations remain required.
[Record implementation](https://android.googlesource.com/platform/system/extras/+/refs/tags/android-16.0.0_r1/simpleperf/cmd_record.cpp),
[environment checks](https://android.googlesource.com/platform/system/extras/+/refs/tags/android-16.0.0_r1/simpleperf/environment.cpp).
Exact source hashes and review boundaries are in the
[source receipt](usb-cpu-profile-source-review.json).

## Evidence and interpretation

Retain capture start/end clock observations, command, terminal exit, drained
stdout/stderr, output size/hash, lost/truncated/throttled-sample diagnostics and
unwind failures. Recheck target PID birth/UID/cmdline/APK, the four policy values
and production/device public samples. An unknown command result is retained and
reconciled, never automatically resubmitted. Do not stop the still-running full
test when simpleperf finishes; retain its own complete terminal/cleanup result.

Start with per-thread hot paths: QA main/UI, RenderThread and test/worker threads,
using sampled stacks and exact module/build identities. Keep ART/runtime,
layout/measure/draw, GC and observer work distinguishable. Use existing matching
symbols and QA mapping where available; keep unresolved frames unresolved.
CPU-cycle samples locate on-CPU work. They do not measure blocking time, GPU or
compositor latency, prove a particular frame's cause, or establish performance
acceptance. Align with retained phase/frame timestamps only where their clock
relationship is actually known; root's trigger alone is not exact stage overlap.

The 8KiB stack ceiling deliberately limits unwind depth. Disabled callchain
joining avoids reconstructed chains; `--no-cut-samples` prevents the automatic
low-buffer stack cut but does **not** prevent sample loss. Report those limits
before interpreting absence of a hot path. Do not silently lower frequency or
expand buffers to manufacture a complete profile; any changed capture is a
separate recorded diagnostic. Keep traced CPU/PSS/timing out of untraced campaign
comparisons. Keep raw perf data, mappings and any stack contents private on
phone/RD; archive only small reviewed public summaries, not the large recording.

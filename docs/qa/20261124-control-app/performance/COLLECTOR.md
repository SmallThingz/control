# ControlPerfMetrics: initial raw recorder

`app/src/androidTest/java/dev/aicore/app/phone/qa/ControlPerfMetrics.java` is a
test-only public-API helper for the independently admitted physical runner. It
does not launch an Activity, select a display, inject input, change settings,
force GC, execute shell commands or impose test timeouts/CPU caps. Runtime
qualification belongs on actual physical CM hardware; no emulator validation.
This change does not wire the helper into `ControlPhysical*` or any manifest.

## Callable API

| Call | Thread / behavior |
| --- | --- |
| `ControlPerfMetrics.open(targetContext)` | Off main. Requires this process's Control QA application/UID (`app.smallthingz.control.uiqa.*`). Creates a unique private output directory; no caller-supplied destination. Runner still owns exact package/artifact/admission verification. |
| `long begin("case-label")` | Off main. One nonoverlapping run; brackets public process CPU sampling with monotonic timestamps. Label is a bounded contract identifier, never UI contents. |
| `Attachment attach(window, "main")` | Main, after Window creation but **before decor attachment/first visible work**. Rejects an already attached decor or another package/UID. Returns a unique recorder window ID. Call for every owned main/dialog Window; the recorder cannot discover omitted Windows or prove ownership itself. |
| `boolean event(runId, "step-start")` | Any thread. Logical `System.nanoTime()` marker with nonblocking queue offer; false means counted loss. It is neither input injection nor a presented-frame timestamp. |
| `snapshot(runId, "settled")` | Off main. Queues one PSS/heap/CPU sample, waits for the owned writer to sample and serialize it, and throws on loss/error. Records request time and actual sampling start/end separately; queue delay is never disguised as the requested time. No periodic scheduler is installed. |
| `end(runId)` | Off main. Samples end CPU/time immediately on the caller. It does not wait for disk or fabricate a compositor/presentation fence. |
| `Attachment.close()` | Main, before retiring the Window. Removes exactly its listener and releases the weak Window reference. No whole-window close/dismiss is performed. |
| `close()` | Off main, never from either owned worker. Removes remaining listeners on main, drains/joins the frame worker, seals producers, drains/joins the writer, then syncs/closes the owned data descriptor and writes the final receipt. Concurrent/repeated closes wait for the same completion. Interruptions are preserved **after** disposal; no arbitrary timeout is used. |
| `outputDirectory()` | Returns the owned path without I/O; preserve this before `close()` so failures can still be archived. |

Do not block the main thread waiting for an instrumentation thread that is
closing this recorder: listener removal needs the main looper. Window tokens
hold only `WeakReference<Window>`; queued records hold primitives, short labels,
run counters and copied FrameMetrics. No Activity, Context, View, Window or
caller callback is strongly retained by recorder fields/queued records. A live
platform callback temporarily supplies its Window argument, which is ignored.

## Concise physical-runner integration sketch

This is integration guidance, not a new runner or an instruction to execute it.
Root/Locke retain all actual physical-display, focus, IME and artifact admission.

```java
// Instrumentation thread, after the physical runner's independent admission.
ControlPerfMetrics metrics = ControlPerfMetrics.open(getTargetContext());
File ownedOutput = metrics.outputDirectory();
try (ControlPerfMetrics capture = metrics) {
    long run = capture.begin("settings-undo");
    try {
        // Runner's main-thread lifecycle hook, after app onCreate has built its
        // Window but before decor attachment/first visible work:
        // attachment = capture.attach(activity.getWindow(), "main");
        // Store/close the token at that Window's lifecycle boundary, not the Activity.

        // Launch/drive/await actual app state through the already admitted runner.
        // At the actual action boundary (including main-thread callbacks if needed):
        if (!capture.event(run, "undo-start")) throw new AssertionError("recorder queue loss");
        // ... existing runner action and independently verified completion ...
        if (!capture.event(run, "undo-logical-ready")) throw new AssertionError("recorder queue loss");
        capture.snapshot(run, "settled"); // Sample cost is explicit, off main.
    } finally {
        capture.end(run); // A workload failure still propagates; close errors become suppressed.
    }
    // On main at normal Window retirement: attachment.close().
    // Runner must independently settle/fence final rendered work before disposal.
}
// Root archives ownedOutput only after successful close, or with the thrown failure
// and partial files if close failed. Never infer success from file existence alone.
```

The lifecycle attachment belongs in the existing runner hook, not a runnable
invoked after `startActivitySync()` returns: by then first visible work may be
missed, and this helper rejects that late attachment. For multiple windows use
separate tokens; do not retain a new Activity-keyed map solely for this recorder.
An in-process `begin` cannot time work before process birth/runner startup.
External cold-launch admission and the presented ready-state endpoint remain
separate evidence. Never label Activity recreation as cold process startup.

## Persistence and bounds

Each open creates `no_backup/control-perf-<random UUID>/` (0700) within the QA
application data directory. Files `records.jsonl` and `summary.json` are created
exclusively with mode 0600 and `O_NOFOLLOW`; there is no overwrite, caller path,
recursive cleanup, export, upload or access to another application's files.
The helper explicitly owns and closes its `Os.open` descriptors. Android's
`FileOutputStream(FileDescriptor)` does not imply descriptor ownership, so the
helper does not rely on that wrapper or finalization for closure.

The frame callback runs on `ControlPerfFrames`, copies `new FrameMetrics(original)`
before returning, and offers the copy to a 1,024-record bounded queue. The
separate `ControlPerfWriter` performs JSON encoding, PSS/heap sampling and file
writes. There is no main-thread serialization or disk I/O. Active Window tokens
are capped at 32, run metadata at 256, labels at 64 characters, detailed error
codes/classes at 32, and raw data at 64 MiB; all error/loss counters remain
uncapped. These storage bounds are not workload durations or CPU restrictions.
There is no retained list of all frames or unbounded executor queue.

Queue overflow never blocks the frame callback or event marker. It increments
session/run loss counters; snapshot/boundary loss throws, event loss returns
false, and any loss makes final close fail after draining. A full data file
preserves the existing prefix, counts discarded records, and still permits a
separate bounded summary. An I/O failure poisons further writes, preserves the
partial file, drains requests and makes close fail. A failed snapshot or writer
termination releases its waiting caller with an error. No error path invents a
sample, retries a workload, or deletes evidence. Missing/truncated summary or an
abrupt process death is insufficient evidence, never a completed run.

## Raw format and conversion boundary

`records.jsonl` uses `format: control-perf-raw-v1` in its header. Record types are
`header`, `window_attach`, `window_detach`, `begin`, `end`, `event`, `frame`,
`snapshot`. All event/callback/sample/boundary nanoseconds use `System.nanoTime`.
Process birth also retains its explicitly named uptime/elapsed-realtime clocks;
the header samples uptime and elapsed realtime separately. These are adjacent
clock observations, not a silently assumed exact conversion across suspend.

* Header: actual package/process name, PID/UID, process birth, API, OS fingerprint,
  observer bounds and `main_process_only` scope. No source/APK identity is guessed.
* Boundaries: `at_ns` immediately before `Process.getElapsedCpuTime()`, `cpu_ms`,
  and `cpu_sample_after_ns`. CPU includes this process's recorder work; it is not
  total device or renderer/helper-process CPU. Observer calibration remains necessary.
* Frame: callback arrival `at_ns`, unique `window_id`, native callback drop count,
  and **all 15 public metrics through SDK 37**: unknown delay, input, animation,
  layout/measure, draw, sync, command issue, swap buffers, total duration, first
  draw, intended vsync, actual vsync, GPU, deadline and frame-timeline vsync ID.
  Unsupported metrics remain `-1`, not zero. DEADLINE needs API 31; vsync ID needs
  API 36. `run_id` attribution uses intended vsync in `[begin,end)`, not callback
  delivery time; records outside any run have null run ID and are preserved.
* Snapshot: request `at_ns`, `sample_start_ns`/`sample_end_ns`, CPU milliseconds,
  `Debug.MemoryInfo.getTotalPss()` in KiB, Java total/free/used bytes and native
  allocated heap bytes. These overlapping measures are not summed. No FDs,
  threads, retired-object counts or missing data are fabricated as zero.
* Attach metadata: reported display ID/mode/dimensions/Hz **at attachment only**.
  Mode dimensions are not floating-window bounds; continuous refresh/thermal
  metadata and actual window geometry belong to the physical runner's proof.
* Final summary: each run's boundary/CPU values, null end for an unended run,
  session and per-run counts/errors/losses; joined-worker state, remaining
  listeners, data-sync result and close interruption. `records_written` means
  successful buffered writes, not durability unless final sync/close also
  succeeds. Native reported drops are bucketed with the reporting callback;
  the identities/timestamps of those missing reports are unknown. Any global
  loss taints the capture, even if an individual run's counter is zero.

`local_recorder_complete` means only that local collection/disposal/persistence
finished without a recorded error. It never proves all owned windows were
attached, app correctness, an input-to-pixel correlation or physical presentation.
Successful close **and** the summary are required; a summary written before a
final filesystem close failure cannot override the thrown error.

No converter is installed by this change. A later conversion to
`control-performance-v1` must join the independent artifact/pairing/configuration
proof, window inventory, continuous refresh/thermal data, correctness results,
actual event endpoints, compositor timeline and resource-retirement observers.
Keep snapshot sampling latency and any out-of-interval samples explicit. Never
set analyzer `complete`, `workload_verified`, `presentation_correlated`,
`environment_continuous`, `retirement_observed` or `all_owned_windows` from this
recorder's local-complete flag. Do not discard failures or silently convert
`-1`, null, losses, missing fields or unsupported metrics to successful samples.

Listener removal and draining the callback looper are **not compositor fences**;
in-flight rendering not yet delivered to the listener cannot be proven complete
by public callback queue drainage alone. An OnDraw/logical marker and a
FrameMetrics duration do not prove when correct pixels reached the physical
display. All corresponding proof/acceptance flags remain false in raw output.

## Validation boundary

Source-only here: root owns Java/AndroidTest compilation and actual physical
execution. No Gradle, device command, emulator or runtime measurement was run
for this helper. Root's focused checks should establish pre-visibility multiwindow
attachment, nonzero copied metrics, snapshot request/sample ordering, exact
event/boundary counts, late callback attribution, repeated close and closed
descriptors, bounded-loss behavior, interruption cleanup and no retained retired
Activity. Preserve any normal-flow failure independently; this helper is not a
reason to expand or replace the current correctness batch.

Public references: [FrameMetrics](https://developer.android.com/reference/android/view/FrameMetrics),
[listener copy/drop contract](https://developer.android.com/reference/android/view/Window.OnFrameMetricsAvailableListener),
[Process CPU/birth APIs](https://developer.android.com/reference/android/os/Process),
[Debug.MemoryInfo](https://developer.android.com/reference/android/os/Debug.MemoryInfo),
[Os descriptor APIs](https://developer.android.com/reference/android/system/Os),
[Android stream FD ownership](https://android.googlesource.com/platform/libcore/+/db41296f4b9b8d9fd0cded98779beaca5b109fb1/ojluni/src/main/java/java/io/FileOutputStream.java).

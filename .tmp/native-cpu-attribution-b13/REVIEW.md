# Native CPU attribution for b13 Settings

**Smallest available candidate: the device's existing Perfetto `linux.perf`
callstack sampler, scoped to the exact QA process.** No new framework, app
instrumentation, downloaded profiler or debuggable rebuild is needed for this
documented route. Android permits shell profiling of a non-debuggable app when
its effective profileable/shell flags allow it. This is capability guidance,
not a claim that a native capture has succeeded. [Android profileable contract](https://developer.android.com/guide/topics/manifest/profileable-element)

The retained `b13-normal-trace-01/ready-1` files independently read from the
HOST show API36, shell UID2000, Perfetto **v51.2**, zero tracing sessions at that
past observation, and `linux.perf` registered by `traced`. `linux.ftrace` and
`linux.process_stats` are also registered. Query terminal/drain/exit0 and its
10748-byte stdout hash agree. Exact paths/hashes are in `evidence.json`.
This old query is not current admission, a current PID binding, or proof that
the lazy sampling producer can open events and obtain this app's callstacks.
The requested app's shell-profileable/non-debuggable identity is supplied by
the task; this lane did not inspect an installed APK or query the device.

The v51.2 CPU guide documents per-CPU timer sampling with userspace unwinding
outside the target process. My proposed starting point is one `linux.perf`
source using `SW_CPU_CLOCK`, 100Hz per CPU, and userspace callstacks. This avoids
requiring hardware PMU counters. The existing normal-trace transport can carry
it; no `cpu_profile` script download is necessary. [Version-matched CPU guide](https://raw.githubusercontent.com/google/perfetto/v51.2/docs/getting-started/cpu-profiling.md)

Root's minimal later check, after fresh **separate** admission:

1. Confirm the Java sampler and other profiling work have terminally ended
   through their owners; an empty Perfetto session list cannot exclude an
   independent Java/simpleperf profiler. Reuse the normal exact device,
   installed-artifact/UID and current process-lifetime guards.
2. On the admitted device transport, run only
   `/system/bin/perfetto --query-raw` first. Retain terminal stdout/stderr and
   verify `linux.perf` registration and no conflicting session. This is the
   smallest non-capturing service check; it cannot validate target unwinding.
3. If present and the actual APK permits profiling, a separately authorized
   single native-sampling attempt can establish usability. Bind both the
   fresh TGID and exact cmdline `app.smallthingz.control.uiqa.cloud` in
   `callstack_sampling.scope`; never reuse the old snapshot PID. Set
   `kernel_frames:false`, retain the default userspace DWARF unwinder, and
   leave extra process/shard scopes unset. Multiple scope constraints are all
   evaluated; kernel-frame permissions are unnecessary for this question.
   [v51.2 configuration contract](https://raw.githubusercontent.com/google/perfetto/v51.2/protos/perfetto/config/profiling/perf_event_config.proto)

There is deliberately no executable capture script or admitted configuration
here. Do not copy the documentation's duration limit or the old trace's size
limit. Root would explicitly start and stop only its new owned session, drain
it and preserve every failure/partial output: no elapsed-time kill, runtime or
file cap, automated retry, forced termination of another session, property/
permission change, root escalation or global CPU setting. Sampling frequency
is a statistical rate, not a runtime bound; the kernel may throttle it.
[Timebase semantics](https://raw.githubusercontent.com/google/perfetto/v51.2/protos/perfetto/common/perf_events.proto)

Before attribution, require actual samples with PID/TID and resolved or
explicitly partial callstacks for this process's **RenderThread**. Inventory
sample counts, missing callstacks, unwind errors, skipped samples, producer
stops and kernel-record loss before any ranking. Lost-record timestamps do
not identify the precise lost interval. Empty samples are inconclusive;
registration or command exit0 alone is not success. [PerfSample evidence fields](https://raw.githubusercontent.com/google/perfetto/v51.2/protos/perfetto/trace/profiling/profile_packet.proto)

For attribution specifically *inside* DrawFrame/flush, retain the existing
HWUI/scheduling events in that same single Perfetto session and validate its
clock mapping before selecting matching sample timestamps. This is not a
second profiler. New samples cannot be timestamp-joined to the old b13 attempt.
Report self/leaf and inclusive counts separately; at100Hz a13ms running
interval offers very few samples, so two frames cannot support a stable
function-cost estimate. CPU sampling does not measure GPU execution or explain
off-CPU waits. These are interpretation limits, not an app-fix hypothesis.

Keep module/build-ID/relative-address attribution if names are missing.
Native symbol resolution requires matching ELF/debug symbols; the app's R8
mapping cannot name private HWUI/Skia/vendor functions. Do not substitute
another OS/vendor build or download symbols in this lane. [Native symbolization versus Java deobfuscation](https://perfetto.dev/docs/learning-more/symbolization)

`android.heapprofd`/`android.java_hprof` in the inventory are memory profilers,
not substitutes for CPU attribution. Built-in simpleperf is a documented
profileable-app fallback, but its device availability was not observed here;
the registered Perfetto path is the smaller change to the existing workflow.
No fallback execution is authorized by this report. [AOSP Android16 simpleperf](https://android.googlesource.com/platform/system/extras/+/android16-release/simpleperf/doc/android_application_profiling.md)

The DrawFrames15.610/14.015ms, Running13.484/11.403ms and inclusive
flush7.418/6.948ms values are root-reported motivation, not recomputed here.
No processor/test/profiler/build/device execution, new credential request or
app/source edit occurred. Only the exact retained HOST directory was read and
official primary documentation/source consulted.

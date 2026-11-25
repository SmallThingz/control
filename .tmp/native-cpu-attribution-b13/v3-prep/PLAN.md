# Native CPU addition to the existing V3 normal trace

**Config preparation only; not ready for device admission.** The concrete
missing fact is the OEM's `traced_perf` lifecycle. V3 checks restoration of
`persist.traced.enable` and traced/probes/relay, but never observes
`traced_perf`. No runnable replacement controller was invented here.

The exact retained V3 is `B/b13-normal-trace-control-v3.py`,
SHA256 `8e712094d0c96aaccf06b890159714b693c3fe0c256ae49a6dbd8be280296259`.
B and all seven host dependency descriptors are in `bindings.pending.json`.
Their bytes were read on the HOST only. Original sources/outputs are unchanged.
The JSON retains HOST AST observations for the transport and protected phases.
Their serialization was not reproduced locally, so they are not a validation
gate. The exact whole-source SHA256 is the binding authority. Two failed host
validation attempts are preserved separately. No derivative was executed and
the missing perf-service guard has not been implemented.

## Minimal conditional config

`native-cpu.pending.pbtxt` preserves every original frame/sched/process source,
buffer, clock and write setting. It changes only comment/session identity and
appends one `linux.perf` source. The fresh TGID token deliberately prevents
accidental use as an admitted config. Root must bind current QA TGID **and**
exact cmdline after future fit, with its UID, birth ticks, boot, APK/source and
profileable identity; do not reuse the old ready-1 PID or infer identity from
PID alone. Both scope constraints apply. Userspace DWARF callstacks are
requested; kernel frames and extra process/shard scopes are absent.
[v51.2 sampling schema](https://raw.githubusercontent.com/google/perfetto/v51.2/protos/perfetto/config/profiling/perf_event_config.proto)

The software CPU clock requests 100Hz per CPU and BOOTTIME timestamps, which
v51.2 recommends for software events. Frequency is not a runtime limit and the
kernel can throttle it. The existing 16MiB service buffer is unchanged; it is
not a file cap. No duration, file-size stop, memory-stop override or watchdog
was added. **The inspected V3/current config already has no duration/file cap**;
the earlier REVIEW.md reference to an old trace's size limit must not be read
as a statement about this V3.
[v51.2 timebase schema](https://raw.githubusercontent.com/google/perfetto/v51.2/protos/perfetto/common/perf_events.proto)

Reuse exact `root-b13-normal-navigation-diagnostic-01.py` (9e2eb80c…):
Settings, Back, Settings, Back; two cycles, the same 0.5s quiet periods,
fresh structural guard before/after every action, uptime boundaries and PNGs.
Only fresh context/fit/point/source bindings and exclusive new output paths
would change. No new input harness, extra workload, instrumentation or
simultaneous profiler. Java sampling must have terminally ended and its owner
released the work; zero Perfetto sessions alone does not prove that.
Fresh pending fields and reserved, uncreated paths are explicit in the JSON.

## Smallest read-only OEM check, for root later

Retain the following five individual argv results through the existing exact
transport, including raw stdout/stderr, terminal/drained state and exit code:

```text
/system/bin/getprop init.svc.traced_perf
/system/bin/getprop persist.traced_perf.enable
/system/bin/getprop traced.lazy.traced_perf
/system/bin/getprop sys.init.perf_lsm_hooks
/system/bin/cat /system/etc/init/traced_perf.rc
```

This reads known properties and one known file. Missing/denied/different
service definition remains a concrete hold, not permission to search broadly,
start another profiler, change security/kernel state or force service
properties. No commands above were run by this lane.

The upstream v51.2 init definition starts the daemon lazily when the perf LSM
hook is present and the lazy property is set; an independent persistent
property can force it on. Its service initially is disabled. This is source
knowledge, **not an observation of the OEM device**.
[Exact upstream init definition](https://raw.githubusercontent.com/google/perfetto/v51.2/traced_perf.rc)

The service's built-in producer registers `linux.perf` before the sampling
daemon is running. It sets the lazy property on setup and clears it after the
last instance with an asynchronous delay. Thus the historical registered
source is not event-open, unwinding or restoration evidence.
[Exact v51.2 lazy producer](https://raw.githubusercontent.com/google/perfetto/v51.2/src/traced/service/builtin_producer.cc)

## Precise V3 additions after those facts, not a new controller

- **Before enable/start:** retain V3 identity, exact baseline and unique-path
  gates; additionally save all four perf properties plus OEM init-file hash.
  The simple conditional case is stopped / empty / empty / 1 respectively,
  with a matching lazy-service definition. This case is not yet observed.
  A forced/running/unknown service needs ownership reconciliation, not a stop.
- **Ready/start:** add `linux.perf` to required registered sources in a fresh
  query (prefer `--query-raw` with a version-bound decoder); require zero
  conflicting sessions. Preserve the existing V3 readiness guards. Do not
  enable anything solely to perform the five read-only checks. Later admitted
  enable/ready remains the existing V3 lifecycle. Bind the fresh QA process
  immediately before start and verify its same lifetime afterward.
- **Active evidence:** retain the perf-service/lazy observations after start;
  registration, background-wait exit0 or daemon running cannot prove usable
  samples. Missing sample output remains inconclusive. These are observations,
  not additional property writes or a second profiling attempt.
- **Stop/restore/export:** keep exact owned-client PID/birth/cmdline stop,
  unknown-start reconciliation, draining, zero-session check, original service
  restoration and trace pre/post hash checks. Never signal `traced_perf` or
  force its lazy/persistent properties. Add equality to the four saved perf
  properties to restoration confirmation **and the export gate**, retaining
  transition/unknown outcomes until actually reconciled. No elapsed-time
  kill, automatic capture retry or fixed delay declared as restoration.
  The upstream delayed lazy cleanup means an immediate mismatch is not a
  successful restore. V3's old restoration flag by itself is insufficient.

These are the exact remaining source edits to the existing V3 after OEM facts
are known, not authorization to run the template or relabel V3's old checks.
All historical stop/restore/export evidence and failures remain untouched.

## Attribution limits

Check actual target RenderThread sample coverage, stack/unwind errors, skipped
samples, producer stops, kernel-record loss, trace packet loss and frame/sched
coverage before ranking symbols. Preserve raw duplicates/errors; do not dedup
or turn sparse samples into complete-frame coverage. The software CPU clock
does not by itself select exclusively user-mode CPU time; omitting kernel
frames does not prove all counted time is userspace work. CPU samples do not
measure GPU execution or off-CPU delay.
[Actual sample/error fields](https://raw.githubusercontent.com/google/perfetto/v51.2/protos/perfetto/trace/profiling/profile_packet.proto)

Join only this new trace's verified clock/timeline/thread identity. At100Hz,
individual 11–15ms frames can have very few samples; the unchanged four inputs
may support only limited attribution. Report self and inclusive weights
separately. Unresolved native modules stay unresolved without matching ELF
build-ID symbols; R8 maps cannot name private native routines. No performance
pass or product optimization is inferred.

Validation is host text/JSON/hash/AST inspection only. No protobuf compiler,
device query, app build, profiler, download or capture ran.

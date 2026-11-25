# Minimal ordinary903 navigation trace

Root's selected first use is a short ordinary Home/Settings diagnostic on the
already installed903, ending when root finishes its observed2-5 cycles. It is
not the100-cycle controller, a baseline comparison or a qualification pass.
No product patch, new APK, library, dependency or instrumentation is included.

Use `usb903-navigation-diagnostic-01.pbtxt` exactly (1053B,
SHA256477c21f0911a54aee1548f357b0789830b37729d6495a2b93aa5a83ce7ac29d0).
It selects FrameTimeline, QA gfx/view atrace markers, sched_switch/sched_waking,
and on-demand process-age metadata. The16MiB service buffer streams every1s;
there is no file-size or duration stop. All loss/truncation remains reportable.

Actual USB v51.2 help is retained as `evidence/usb51-perfetto-help.stderr`
(SHA256bc650852825eeb3998788a362e4b33ab9acf69688003367d556eba6750d5c511).
It documents `--background-wait`, source-start acknowledgement, the returned
background PID and graceful TERM. Its built-in up-to30s startup acknowledgement
is a CLI initialization behavior, not a diagnostic/workload deadline. No new
watchdog or elapsed workload limit is added. Detached mode is unnecessary.

## Root-owned start and stop

Root already established the standard traced enable/query/restore route. Do not
run this packet automatically or replay the earlier failed query. During root's
actual cooperative device interval, use a fresh owned output directory/file and
the exact staged config hash. Keep its unique_session_name exclusive to this run.
Root supplies CFG and NEW_TRACE as actual **phone** paths; no existing trace is
overwritten. The parser lane has not staged or started anything on the phone.

For this handset, stage the verified config under `/data/misc/perfetto-configs/`.
Root's first actual start could not read its config under `/data/local/tmp` and
returned exit1 before capture. Root retained that failure, copied the same config
to `/data/misc/perfetto-configs`, and observed source acknowledgement exit0.
Shell readability alone therefore does not establish Perfetto config access.
This is root-reported execution evidence; no device action was repeated here.

```sh
/system/bin/perfetto --background-wait --txt -c "$CFG" -o "$NEW_TRACE"
```

Retain argv, stdout/stderr, exit/EOF and the returned **phone Perfetto PID**. Exit0
acknowledges source start. Record that exact process's UID, boot, start ticks and
cmdline; a host DC session ID/PID is not its identity. Only then perform ordinary
root-owned navigation, retaining actual start/end uptime and window/input state.
If startup returns an error or unknown result, preserve it and reconcile the
existing session instead of dispatching another start.

After the observed diagnostic finishes, freshly match the same phone
PID/start-ticks/cmdline to the owned consumer before the documented graceful stop:

```sh
kill -TERM "$OWNED_PHONE_PERFETTO_PID"
```

This is not a signal to SurfaceFlinger, traced, the app, any RD process, or an
unidentified shell. No killall/pkill, KILL, automatic retry or force-stop. Preserve
the exact stop result. Reconcile the owned session's absence with service query,
drain any owned original async stream, and wait for the output to close before
hashing/transferring it. Startup exit0 is not a final-flush receipt. Loss/flush
failure or uncertain file completion remain explicit; keep the whole trace.
Root restores the original service/property state only after owned capture stop
and readback are reconciled. This document performs no service action.

Root's foreground alternative is supported without a detach framework:

```sh
printf 'CONTROL_TRACE_PID=%s\n' "$$"
exec /system/bin/perfetto --txt -c "$CFG" -o "$NEW_TRACE"
```

Keep that async phone session owned. The marker precedes exec and is not itself a
source-start acknowledgement; verify the actual cmdline/session start separately.
Apply the same exact-process TERM check and drain the original session to terminal
completion before file readback. The acknowledged background route is the simpler
selected default; do not start both routes.

## Scope and immediate analysis

App-specific atrace selection names only the QA package. Scheduler events still
include other scheduled task IDs/names, and on-demand process descriptions can
include metadata for observed tasks. System gfx/view events can also appear.
This is not an app-only privacy filter. It adds no wildcard app selection,
all-process startup scan/poll, logcat, input payload, Binder payload, networking,
heap dump, FD resolution or process-memory collection. Keep the full raw trace
private on RD; do not discard inconvenient frames or publish unrelated rows.

After capture, inspect the exact app PID and externally observed thread/window
timeline, main-thread doFrame/measure/layout/draw slices, RenderThread work,
scheduler running/runnable/blocked intervals and FrameTimeline endpoints.
Return all matching process lifetimes first; do not silently pick the first PID
match or infer an exact surface from a substring. The existing v49 tables
`slice`, `__intrinsic_track`, `thread`, `process`, `sched`, `thread_state` support
this raw inspection. Preserve null birth, missing layer generation, dropped or
unmatched frames and ambiguous identities alongside any useful hot-path evidence.

The full `report.py` intentionally expects200 transitions and stricter identity
evidence. Do not fabricate its ledger or weaken its acceptance gates to admit
this short diagnostic. Missing strict fields do not block separate raw analysis;
they bound attribution, and no short-run production/performance pass follows.
The prospective462b65bd product patch remains separate from captured903 bytes.

## Actual v49 compatibility observation

The pinned10,935,344B host ELF SHA2566af6f87e6521eec186e74c68c0c6eeeeb557556e368d0e4f563be5ce5d9d936b
was inspected on RD without a device recording. `--help` exited0. A first schema
invocation without the required positional input exited1; it is retained. The
same schema query with `/dev/null` initialized the database and exited0, loading
zero trace bytes. This was schema introspection, not another synthetic suite or
an old performance reanalysis.

All nine extractor schema requirements match. In particular,
`__intrinsic_track` really has `upid` and `utid`; the public `track` view does not.
Do not replace the existing join with `track.upid`. `trace_bounds` declares BLOB
types but the reader validates actual integer values, not declared SQLite type
names. `sched` and `thread_state` columns were also observed for raw diagnostics.
No extractor code or dependency change is needed. Actual capture data can still
have missing values; schema availability does not manufacture identity evidence.

The enable/query stdout was independently rehashed on RD:
d6f0aa2553170c5570de820377cdfcdf651eb08694f7fec27a6dc6b13cc545c0 /7740B.
It records zero sessions, FrameTimeline/frame from SurfaceFlinger producer14,
and ftrace/process_stats from producer2. Root reports stop0/restored literalfalse;
that historical successful probe is not a currently running capture.

Config fields were checked against primary v51.2 definitions:
[TraceConfig](https://github.com/google/perfetto/blob/v51.2/protos/perfetto/config/trace_config.proto),
[FtraceConfig](https://github.com/google/perfetto/blob/v51.2/protos/perfetto/config/ftrace/ftrace_config.proto),
[ProcessStatsConfig](https://github.com/google/perfetto/blob/v51.2/protos/perfetto/config/process_stats/process_stats_config.proto).
The source hashes and exact observed help/schema records accompany this packet.
Root subsequently reports the ordinary903 short trace completed, caller restored,
and tracing properties restored to literalfalse with services stopped. Planck owns
analysis of that new trace. The initial config-path failure remains separate;
neither capture completion nor this guidance update establishes performance
acceptance. Exact raw execution receipts remain with root.

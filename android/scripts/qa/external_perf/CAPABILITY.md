# Offline schema and evidence requirements

This reference describes the pure analysis checks implemented by
[extract.mjs](extract.mjs), [report.mjs](report.mjs) and [pair.mjs](pair.mjs).
See the [reader contract and commands](README.md) for external input descriptors,
metric definitions and current host usage. It is not a device capability report
or a capture/control runbook. No installed build, connected handset, active
session or accepted performance result is asserted here.

The former device-specific handoff is preserved only in
[Git history at 104ec7f8](https://github.com/SmallThingz/control/blob/104ec7f8dc2fc20f29a07e51f58d18268c2f0b54/scripts/qa/external_perf/CAPABILITY.md).
Its device serial, source registrations, capture instructions and historical
receipts must not be treated as current state. JSON/JSONL records live in
external evidence directories or history, not alongside these source files.

## Schema inspection for an existing trace

`extract.mjs` probes the exact supplied trace through the explicitly supplied,
hash-pinned v49 processor. Each probe is
`SELECT name,type FROM pragma_table_info('<table>')`; required columns are:

| Table | Required columns |
|---|---|
| `slice` | `id,ts,dur,track_id,name,arg_set_id` |
| `__intrinsic_track` | `id,type,name,upid,utid` |
| `thread` | `utid,upid` |
| `process` | `upid,pid,uid,name,start_ts,end_ts,machine_id` |
| `args` | `arg_set_id,key,int_value,string_value,real_value,value_type` |
| `stats` | `name,idx,severity,source,value` |
| `metadata` | `name,int_value,str_value` |
| `clock_snapshot` | `ts,clock_id,clock_name,clock_value,snapshot_id,machine_id` |
| `trace_bounds` | `start_ts,end_ts` |

The extractor retains schema results, every slice and its arguments, processes,
metadata, clock snapshots, bounds and stats, with SQL/CSV/stderr/terminal receipts.
It never limits the query to a favorable frame subset. An unsupported table or
column makes extraction incomplete; no alternate-version query or invented
default repairs the gap. Runtime values are checked as exact integers where
required; declared SQLite type names do not establish valid values.

`report.mjs` verifies the extractor source pin, query text, command, file hashes
and saved CSV decoding against the supplied extraction. It never starts another
processor pass. Registration of a data source in a historical service inventory
cannot substitute for any of these checks.

## Identity, clock and ownership evidence

The externally supplied manifest binds each arm's package/APK, source/library,
boot, UID, PID, process start ticks, clock tick rate, task, Activity, window,
component and geometry. The fixed historical arm identities and geometry are
contract constraints listed in the README; they are not instructions to install,
launch or reposition a current device. One arm cannot inherit another arm's
identity observations.

An ownership receipt must bind one exact app process and compositor process by
`upid,pid,uid,start_ts,end_ts,machine_id`. `upid` is the processor identity,
not the Android PID. Explicit local `machine_id:null` is allowed; a missing
field is not. App birth must lie in the manifest's tick-derived interval, and
both process lifetimes must cover the whole measurement. Missing trace birth
remains incomplete even when an external process observation exists.

The exact layer name, generation, task/window association and validity interval
need independent hashed evidence. A package substring, matching PID or a layer
listing alone cannot prove ownership. No missing binding is inferred from
another layer or a nearby timestamp.

Trace metadata must contain exactly one `trace_time_clock_id=6`, with matching
boot/machine receipts and full block coverage. Clock snapshots are retained;
host time or a nearest snapshot is never used to convert another trace clock.

## Completed evidence and completeness limits

The reader consumes `control-external-frame-capture-v2`, which binds the actual
trace and observed start/stop/flush outcome. A startup acknowledgement or an
upstream `control-external-navigation-capture-ready-v2` receipt is insufficient.
The completed receipt requires `max_file_size_bytes:null`, a positive integer
`buffer_bytes`, `max_duration_ms:null`, natural completion and continuity
assertions, and evidence of full-span capture. Buffer allocation is not a file
cap. No workload deadline or file-size threshold is introduced.

All loss, truncation and parser-error checks remain active. Successful final-flush
stats and external flush evidence are both required. External assertion fields
are a trust boundary: consistent hashes and true booleans do not independently
prove device observations.

The strict ledger contains 200 ordered transitions and the specified return
settles. A short diagnostic or failed prefix cannot be made complete by inventing
rows or weakening that workload. Partial observations may support separately
qualified raw analysis; they do not establish a successful arm.

Frame checks require the expected/actual FrameTimeline process tracks, typed
surface/display tokens, exact layer ownership, complete joined durations,
valid predictions and known non-dropped presentation. Missing, duplicate,
unknown and boundary-ambiguous rows remain visible. The README defines separate
app-completion and display-presentation distributions and their denominators;
there is no causal transition-to-frame attribution.

A pair needs both real arm reports and a nonoverlapping baseline-before-candidate
order under the same context. Missing arms are not replaced with unrelated
historical or instrumented measurements. Every result remains descriptive with
`performance_acceptance:false`; structural completeness grants no CPU
confidence, observer-cost subtraction, app-only causal claim or campaign pass.

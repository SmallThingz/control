# Root capability inspection and first-use handoff

Historical capped reader: commit `094afc3722de51936a7f1fda9be6a66eaef28ccd`.
The narrow current no-file-cap amendment follows that commit; executable paths:
`scripts/qa/external_perf/{extract.py,report.py,pair.py}`. No additional dependency,
APK, observer build or host test run is needed. The 32 retained host controls are
synthetic; they do not establish the USB capabilities below. The original 903/06
strict result and its failed p95 values remain separate and unchanged.

## First useful read-only command

Root alone uses the **existing** pinned smart-socket transport to exact USB serial
`MZONCYTO5DW8Y9S8`, after its ordinary fresh transport selection. Run:

```sh
/system/bin/perfetto --query
```

This is a tracing-service inventory query, not a trace start. Retain the actual
argv, USB selection receipt, caller, stdout, stderr, drained terminal/exit and
SHA256/size of each stream. Name the receipt `perfetto-query.json` in a new owned
RD evidence directory; no path name is an acceptance requirement. No new ADB
server, connection, root request, emulator, process scan, signal or phone input
is part of this inspection. Do not run it from this parser lane.

The selected capture needs these registered data-source names, with their actual
producer/registration identifiers retained rather than guessed from the name:

| Source | Required observation |
|---|---|
| `android.surfaceflinger.frametimeline` | Registered on this USB tracing service; actual expected/actual surface/display events still need the eventual trace. |
| `linux.ftrace` | Registered; the intended `gfx` and `view` atrace categories are available. |
| `linux.process_stats` | Registered; the intended on-demand metadata path must produce PID/UID/process birth for the exact app and compositor. |

If the chosen config also names `android.surfaceflinger.frame`, require that name
in the inventory too. Do not silently remove an unsupported requested source.
Version/help and category inventory are separate read-only commands if needed:

```sh
/system/bin/perfetto --version
/system/bin/perfetto --help
/system/bin/atrace --list_categories
```

A nonzero, denied, incomplete, unrecognized or empty response is an explicit
capability gap. Retain it; do not start a session to compensate. If this device's
help requires a different query flag, bind that observed supported command in a
separate receipt rather than guessing flags or retrying the same unknown request.
This document claims no successful command result. Producer registration alone
does **not** establish SQL schema, data continuity, usable process birth, or layer
ownership, and cannot set a final report to complete.

## Bind identities without a process/layer-name shortcut

Reuse the controller's actual normal-launch/fit observations for each arm:
package and APK hash, source/library, boot ID, UID, exact PID, `/proc/PID/stat`
start ticks, clock tick rate, task, Activity token, window token, component,
display0/rotation0/density421 and `[40,300,1040,1900]`. These are per-arm actuals;
the baseline cannot inherit the candidate's PID, data, fit, screenshot or tap.
The controller's existing reads supply boot/uptime/process/tick observations;
there is no extra scan in this reader or this spec.

The root-owned window/layer receipt must additionally identify the actual layer
name **and generation**, its task/window association and validity interval, plus
the exact compositor process and its birth/UID. Keep the raw window/surface
observations used for that association as hashed evidence. A SurfaceFlinger
layer-name listing or matching package substring alone is insufficient. Do not
invent a token mapping, choose the newest similarly named layer, or substitute an
old CM/USB surface. If the available read-only surface/window interfaces cannot
establish that association, report the exact missing field and hold that arm.

`externalownership.json` uses the schema in README: raw trace upid/process fields
are filled only after actual extraction. `upid` is a processor identity, not the
Android PID. Bind every exact process row's `upid,pid,uid,start_ts,end_ts,machine_id`.
Explicit local machine null is allowed; missing machine is not. App `start_ts`
must lie in the observed tick-derived birth interval and both process lifetimes
must span the measurement. Missing trace birth stays incomplete even if the
external `/proc` sample is known. This is a documented limitation, not permission
to broaden collection to all processes or change the ownership gate.

The external ownership/capture booleans are root-observed assertions with raw
evidence, not capabilities demonstrated by this host code. A prepared JSON with
true fields is not independent proof of the device facts.

## Capture-ready versus completed trace

The first readonly inventory is useful immediately. A measured arm additionally
requires the root-owned full-span capture already acknowledged before its first
guard/input, with the exact config SHA bound into Planck's
`control-external-navigation-capture-ready-v2` receipt. That ready receipt is an
upstream start assertion, not the completed `control-external-frame-capture-v2`
receipt consumed here. The latter binds the actual trace and stop/flush outcome.

Use the same selected sources/policy for A and B. Both ready/completed receipts
require `max_file_size_bytes:null`, positive integer `buffer_bytes` for the actual
allocation, and `max_duration_ms:null`. A 16MiB in-memory buffer allocation is
allowed; it is **not** a trace-file cap. Stream until explicit natural stop and
flush. Omit `max_file_size_bytes` and `duration_ms` from the actual Perfetto
configuration; do not substitute a different large cap or a zero-valued field
whose semantics have not been established. Do **not** use the historical proposed
profile's 16MiB file ceiling or `duration_ms:15000`. All truncation/loss checks
remain; no trace size comparison can cause an abort. On-demand process metadata must keep the
existing no-scan/no-poll intent (`scan_all_processes_on_start:false`,
`proc_stats_poll_ms:0`, `record_process_age:true`) where supported. This is a
config requirement to verify, not an instruction to start a trace or introduce
an unreviewed capture helper. Unsupported settings are reported, not replaced.

Stop/flush after the final identity check and 250ms return settle, or retain a
failed prefix. The capture owner must supply actual start/stop intervals, trace
bytes/hash, same-boot/machine/clock evidence, continuity and final-flush receipts.
Do not kill an unknown child, impose a watchdog, replay input, truncate a late
tail, or convert a partial arm into a new successful attempt. All screenshot and
guard costs remain inside the measurement. Actual artifacts stay on RD.

## Exact schema inspection — part of one extraction

Do not reanalyze an old recording to infer current USB support. Once the new
root-owned trace is complete, `extract.py` performs these schema probes as part
of its single extraction invocation, using the pinned existing v49 executable.
Each probe is `SELECT name,type FROM pragma_table_info('<table>')`; the checked
columns are:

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

The extractor keeps the schema results and every raw selected-table row with
SQL/CSV/stderr/terminal receipts; it does not run only a favorable frame subset.
An unsupported table/column is explicit incomplete evidence, with no fallback
query against a different version or invented default. Report decoding reuses
those saved query outputs and never starts a second processor pass.

Actual trace checks then require: one `trace_time_clock_id=6`, same boot/machine,
full block coverage; `android_expected_frame_timeline` and
`android_actual_frame_timeline` process tracks; typed Surface/Display tokens and
exact Layer name; complete expected/actual rows; valid predictions; explicit
successful final-flush stats and no loss/parser errors. Clock snapshots are
retained, but host time or nearest snapshot is never used to convert a different
trace clock. Missing birth/token/layer coverage remains visible and incomplete.

## Deliverables to the capture/controller owner

1. Initial capability inventory streams and terminal receipt, with unresolved
   fields stated explicitly. Root can collect this before any archive polish.
2. Per-arm actual controller manifest/ledger/result plus immutable raw evidence.
3. Full trace, its complete capture receipt, and exact external ownership receipt.
4. One `extract.py` output directory; an arm-inputs envelope binding those six
   inputs; one `report.py` output. Schema/clock/loss/duplicate/unknown rows are
   retained regardless of outcome.
5. One `pair.py` result bound to the two arm reports, only if both arms actually
   exist. Missing B is not replaced by an instrumented or historical candidate.

The pair remains descriptive with `performance_acceptance:false`; it grants no
app-only causal result, CPU confidence, observer-overhead subtraction or campaign
pass. The original instrumentation failure and all other functional, IME,
provider, lifecycle and memory obligations remain intact. Further evidence is a
root decision from actual results, not an automatic retry or twelve-slot mandate.

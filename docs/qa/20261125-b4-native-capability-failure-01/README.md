# First b4 native capture: no target sampling evidence

**The retained trace contains no successful native samples or stacks. All 8,104 raw PerfSample records say `PROFILER_SKIP_NOT_IN_SCOPE`, and none names target PID3019.** This is neither target unwind/permission failure evidence nor proof that target sampling works. Root reports that the controller failed before all four measured navigation inputs; warmup preceded tracing. No navigation timing, main/RenderThread ranking or performance acceptance follows.

The exact trace is `B/native-cpu-normal-trace-v4-01/export/trace.pftrace`, 637,323 bytes, SHA `9ab4923e12fb0597609c2414013249995bd518ef77411fe988773adcc950ff1b`, where `B=/mnt/downloads/dev/ai/control/.worktree/e4c20fb-final-rd/.tmp/usb-qa-e4-20261124`. Analysis stays in the sibling `planck-capability-analysis-01/`. The full raw trace, query CSV/decoded rows and all wire records remain there.

## Actual result

| Observation | Result |
| --- | --- |
| Trace bounds | 938913659637424–938923742355886ns; span10.082718462s |
| Trace clock | Explicit BOOTTIME6 |
| Perf sessions / CPU counter tracks | One session; eight cpu-clock tracks, CPUs0–7 |
| Imported samples / counter values | 0 / 0 |
| Callsites / frames / mappings / symbols | 0 / 0 / 0 / 0 |
| Raw PerfSample records | 8,104, all reason4 `NOT_IN_SCOPE` |
| PID0/TID0 out-of-scope records | 7,932; retained without invented process attribution |
| Target PID3019 records | 0; target also absent from imported process/thread rows |
| Raw unwind-error / kernel-loss / producer-event fields | None; this is not successful coverage proof |

[result.json](evidence/result.json) SHA `4ad8c27bf83bc4adb95dac3398a2112bc9a609dd5146ef1bbcf662a1f2d7323b` retains the counts, actual metadata/configuration, warning rows and limitations. [wire-summary.json](evidence/wire-summary.json) retains all74 PID/TID/reason groups. There is no inferred app identity from a label or a previous capture. Root's retained binding names b4/1037856, libraryd3, PID3019/UID11519/birth93878549ticks; the trace cannot independently corroborate that target lifetime.

## Minimum analysis performed

One invocation of the existing v49 processor, SHA `6af6f87e6521eec186e74c68c0c6eeeeb557556e368d0e4f563be5ce5d9d936b`, used [query.sql](evidence/query.sql). It combines the prepared inventory/native-row extraction without frame queries or guessed process IDs. Exit0; trace and processor hashes match before/after. Full stdout/stderr bindings are in [terminal.json](evidence/terminal.json). No second SQL query or old-trace reanalysis occurred.

Because v49 collapses all skip reasons into a count and returns before inserting a sample, the aggregate8104 alone cannot diagnose the cause. A small [wire decoder](evidence/decode_perf_wire.py) then read the same retained file once, using the published v51.2 fields: Trace.packet1, TracePacket.perf_sample66, and PerfSample.sample_skipped_reason18. It consumed all8,834 top-level packets, observed no compressed packets, retained every perf record/field, and matched the SQL skipped count exactly. All8,104 records contain only fields1/2/3/5/6/18. The decoder's terminal0 is preserved in [wire-host-terminal.json.gz](evidence/wire-host-terminal.json.gz). This is a bounded diagnostic decoder, not a new general trace framework.

Primary contracts: [v51.2 Trace](https://raw.githubusercontent.com/google/perfetto/v51.2/protos/perfetto/trace/trace.proto), [TracePacket](https://raw.githubusercontent.com/google/perfetto/v51.2/protos/perfetto/trace/trace_packet.proto), [PerfSample/reasons](https://raw.githubusercontent.com/google/perfetto/v51.2/protos/perfetto/trace/profiling/profile_packet.proto), [v49 skip importer](https://raw.githubusercontent.com/google/perfetto/v49.0/src/trace_processor/importers/proto/profile_module.cc). No dependency, processor update, download of binaries or device operation was needed.

## Configuration, warnings and decision

The [recorded configuration](evidence/trace-config.observed.pbtxt) contains the intended PID3019 and exact QA cmdline, SW_CPU_CLOCK100Hz, BOOTTIME, user DWARF and no kernel frames. The original staged config SHA is `e10d097560cb1451f5bb521fec6f056f12151be38bf91c1eeffcd8fe753c6ba7`. A16MiB DISCARD buffer and1s file writes remain; no duration/file-size cap is present. Reader warnings `config_write_into_file_no_flush=1` and `config_write_into_file_discard=1` are retained. They are configuration concerns, not quantified observed losses or an explanation for absent target samples. No nonzero stack/interning error was observed. No missing indexed loss row is promoted to a measured zero.

Root reports start0, failure on the lazy-property assertion before navigation, exact-owned stop, and final restoration after a single guarded `ctl.stop traced_perf`. The inspected final restore receipt explicitly distinguishes exact properties from initially-unset→stopped service state. This analysis does not overwrite lifecycle receipts or historical active/completion flags. Halley owns the lifecycle correction; findings were sent via Pascal for relay.

**Next action:** retain this failed attempt, complete the separately owned lifecycle fix, and assess actual target samples in the next root-authorized unchanged-b4 navigation capture. This trace justifies neither broadening scope/privileges nor a product patch. Unwind quality, matching ELF build IDs and Java/native main/RenderThread attribution remain unestablished. No navigation retry, capture, phone query or source change was performed by this analysis lane.

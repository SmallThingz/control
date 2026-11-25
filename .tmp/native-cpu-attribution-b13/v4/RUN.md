# Native CPU V4 — host source, fresh root admission required

This is a derivative of exact V3 `8e712094…`, not a new capture framework.
The original streaming transport, process checks, owned trace-client stop and
general tracing restore are unchanged. Existing export predicates remain in
order, with additional native-service restoration checks. No device call,
capture, download, app build or kernel/security change ran in this lane.

The normal-input derivative preserves the original `structural()` function
and two-cycle/four-input loop byte-for-AST: Settings, Back, Settings, Back,
same half-second quiet periods, fresh guards and PNGs. Only its output/fit/image
bindings and an admitted native-capture prerequisite were added.

## Actual OEM facts and the permitted transition

Root's retained HOST receipt is
`B/native-perf-oem-read-01/result.json`, SHA256
`43b200c21c76cfd2969623accec759441db44e58cf99152429c94266372841ab`.
The actual init file is 2137B, SHA256
`757876dc3c2c849394c600b5b823d7a1cd45cb8ba63923c90020be45525341eb`;
the controller rehashes this exact file. Observed properties were service
unset, persistent `false`, lazy unset, perf-LSM hook `1`. Future fresh baseline
must again be unset/stopped, `false`, empty, `1`, and exact `pidof traced_perf`
must prove absence. Running/forced/lazy-active/unknown states hold.

This OEM's init rules match the upstream transition: persistent `1` starts
the daemon; `0` normalizes to empty, which with hook1/lazyempty stops it.
Literal `false` does not select lazy start. The new explicitly authorized
property sequence is **1 → 0 → observed normalized-empty/stopped/absent →
false**. No lazy/LSM/security/kernel properties are written. The daemon itself
is never signalled. [Primary init source](https://raw.githubusercontent.com/google/perfetto/v51.2/traced_perf.rc)

Daemon ownership is bound only after the fresh absent baseline and successful
enable: exact PID, UID9999, birth ticks and cmdline. AOSP maps `nobody` to9999;
the actual observed UID and cmdline still have to match. A foreign/restarted
producer is never silently adopted. [Android16 UID definition](https://android.googlesource.com/platform/system/core/+/android16-release/libcutils/include/private/android_filesystem_config.h)

Stopping the original trace client and restoring the original tracing services
comes first. Only then may V4 normalize its owned native producer, after
confirming general tracing is stopped, lazy is empty and its exact native PID
is unchanged. It waits for actual stop evidence before restoring `false`.
The built-in source's lazy-property cleanup is asynchronous; no fixed delay
is treated as proof. [Primary lazy-service source](https://raw.githubusercontent.com/google/perfetto/v51.2/src/traced/service/builtin_producer.cc)

Final persistent/lazy/LSM values must match the baseline exactly, with no native
process. Initially unset `init.svc.traced_perf` may finish **stopped** only with
the owned lifecycle receipts. The result separately reports
`service_state_byte_equal=false` and
`owned_initialized_stopped_transition=true`; it does not call this byte-identical
restoration. Every export repeats the final native and general-service checks.

## Bind once, then review before any phone operation

Copy `binding.pending.json` to a new actual binding; its nulls/false flags are
deliberate holds. Root supplies actual fresh device/boot/transport identity,
QA PID/UID/birth/raw-cmdline hash, APK SHA/bytes/source/library, actual reviewed
fit root/Home PNG/Settings point, and SHA-bound fit/audit/terminal Java receipts.
The driver checks actual QA package UID/APK and process identity before staging;
it checks that same process again before and around the four inputs. It never
selects a replacement PID. Profileable/non-debuggable and source provenance are
root-reviewed audit bindings, not inferred from the PID.

Java sampling must have terminally ended and yielded ownership. The completed
old trace/fit/PID is not a fresh admission. Exact `binding.json` bytes are saved
once under the unique attempt; every subsequent phase requires the same bytes.
The input helper still uses the reviewed b13 fit-helper/engine/reader sources
and UID11519/1000x1600@421/r0 guards; a future candidate requires its **own** fit
and audit bindings. No old b13 fit is relabelled for spacing3c16.

Keep these two files adjacent when staging HOST source:
`b13-native-cpu-control-v4.py` and `native-cpu-v4.pending.pbtxt`.
The template is SHA-pinned and only its one TGID token is replaced. It preserves
the original frame/sched/process sources and adds one100Hz software CPU-clock
source, exact QA TGID **and** cmdline, userspace DWARF, no kernel frames,
BOOTTIME. No duration/file/daemon-memory cap was added. The original16MiB
service buffer and DISCARD policy remain; loss must be assessed.
[v51.2 sampling schema](https://raw.githubusercontent.com/google/perfetto/v51.2/protos/perfetto/config/profiling/perf_event_config.proto),
[software-clock schema](https://raw.githubusercontent.com/google/perfetto/v51.2/protos/perfetto/common/perf_events.proto)

Controller invocation (root only, after review/admission):

```text
python3 -B b13-native-cpu-control-v4.py PHASE '' /absolute/actual-binding.json FULL_BINDING_SHA
```

Normal sequence:

1. `enable-stage`, then `ready`.
2. `native-enable`, then `native-ready`. The latter establishes registration,
   service and ownership only, **not usable stack samples**.
3. `start`, then `process-before`.
4. Run `root-native-cpu-four-inputs-v4.py CONTEXT_JSON X Y HOME_SHA BINDING_PATH BINDING_SHA`.
   These are the same first four arguments as the original normal-input script,
   followed by the exact binding. It admits no stopped/restored attempt.
5. `process-after`, `stop`, `restore` (original V3 operations).
6. `restore-check` can observe general-service settlement while native remains
   forced on; overall confirmation will correctly be false at this point.
7. Once the general services are actually stopped, `native-stop`, then
   `native-stop-check`, then `native-property-restore`.
8. `restore-check`, then `export` only after full confirmation.

All mutation phases have unique exclusive directories and dispatch once.
There is no automated retry or elapsed-time kill. Read-only `ready`,
`native-ready`, `native-stop-check`, `restore-check` permit explicitly chosen
new `-1`, `-2`, … suffixes to observe asynchronous settlement. An unknown
mutation outcome requires separate reconciliation, never replay. Missing or
unreadable metadata holds; it does not authorize permission changes.

Attempt ROOT is `B/native-cpu-normal-trace-v4-01`; normal inputs use
`B/native-cpu-normal-navigation-v4-01`. Device config/stage/trace names are new
`control-native-cpu-v4-01` paths. Old B/b13 evidence is untouched.

## Validation and limits

26 focused host controls passed, with fake transport only. They cover the
native baseline/unknown/foreign states, exact property writes, ownership holds
and truthful initialized-stopped restoration. AST checks prove the original
protected functions/phases/export checks and four-input loop are preserved.
The source-derivation attempt that failed before writing any output is retained.
No actual OEM write permission, daemon startup, unwinding or runtime result is
claimed. No protobuf compiler was run; the pending TGID token is intentionally
not an admitted protobuf value.

Before attribution, inspect target RenderThread coverage, missing/unwind/skipped
samples, kernel-record and trace-packet loss, and same-trace timing. Sparse100Hz
samples over four inputs may be inconclusive. Native names require matching ELF
build IDs; unchanged R8 mapping does not resolve private native functions.
This is a diagnostic, not a performance acceptance run.

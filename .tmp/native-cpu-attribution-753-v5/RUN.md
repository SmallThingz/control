# Prospective 753 native CPU diagnostic — V5

HOST PREPARATION ONLY. Nothing was staged or executed on RD/USB/CM. This packet
is independent of the next 753 full100 validation. No native sampling capability,
performance pass, source-call attribution or current admission is claimed.

Exact candidate: Control `7530138778fd37429fe5d9f00834b32426edfd2e`, library
`7e4b0c382d255d4251e60c81306c35a2eeb1977d`, signed QA
`d3e8eef41bdec5c3f07b9323b3bad8417de0d38e781acd29c575086f9deee52f` / 34,552,153 B.
The app audit is `efcb447d2296138e27ba5622ab9f449f389471fc4ea6a8f70b751ec06efd1464`.
Producer handoff, signing receipt and audit were rehashed locally and cross-bound;
the large APK was not copied or rehashed in this preparation.

The new source/config/input files are siblings here. The root-only controller CLI
remains `PHASE SUFFIX BINDING_PATH BINDING_SHA256`, with an explicit empty suffix
for the first phase. Root must finish a fresh reviewed binding and obtain the
actual exclusive device turn before any phase. `binding.pending.json` is held:
device/boot/transport identity, target PID/birth/cmdline hash, fit root/receipt,
Home PNG, settings point and preceding Java terminal evidence are unset, with
fresh-fit and Java-release flags false. No old PID3019 or fit is carried forward.
The two unchanged quiet intervals per input are not a test/capture time limit.

Reserved namespaces (not created on RD or phone by this preparation):

- Host B: `/mnt/downloads/dev/ai/control/.worktree/e4c20fb-final-rd/.tmp/usb-qa-e4-20261124`
- Controller output: `B/native-cpu-753-normal-trace-v5-01`
- Four-input output: `B/native-cpu-753-normal-navigation-v5-01`
- Phone config: `/data/misc/perfetto-configs/control-native-cpu-753-v5-01.pbtxt`
- Phone staged config: `/data/local/tmp/control-native-cpu-753-v5-01.pbtxt`
- Phone trace: `/data/misc/perfetto-traces/control-native-cpu-753-v5-01.pftrace`

Before a future root invocation, stage the controller and its exact sibling
`native-cpu-753-v5.pending.pbtxt` through the existing host exchange, verify their
manifest hashes, and bind the pending JSON to the fresh 753 fit/process. No new
staging program is supplied and no old output directory may be reused.

```text
python3 -B <staged>/native_cpu_753_v5.py enable-stage '' <actual-binding.json> <sha256>
```

The existing independently invoked lifecycle remains enable-stage, ready,
native-enable, native-ready, start, process-before; then root's same two cycles /
four ordinary Settings/Back inputs, process-after, stop, restore, native-stop,
native-stop-check, native-property-restore and restore-check. Only existing
read-only settlement phases allow distinct suffix receipts. No automatic retry,
watchdog, duration/file limit or security-property write is added. Each state-
changing phase remains once-only in its unique directory, retaining raw unknown
and terminal receipts.

If acknowledged normalization leaves the same owned native producer running,
the separately admitted `native-init-stop` phase from `e6937b2` remains available
with exactly its two fresh owner/state checks and known-terminal prerequisites.
It is not automatic, does not retrigger a property, and cannot stop a foreign or
restarted producer. Independent stop observation, exact persistent restoration,
LSM/lazy preservation and PID absence remain mandatory. Its complete phase body
and supporting cleanup functions are AST-identical to `7f8cb551...4628edb`.

## Availability change

Pre-enable general readiness still recognizes the builtin linux.perf row, because
the real daemon has not yet been started. Native-ready and start now parse the
already collected query, require exactly one real `perfetto.traced_perf` producer,
join its ID to its `linux.perf` row, and bind its PID/UID to the exact owned native
process. Unknown table format, alias, flags, duplicate rows, builtin-only, foreign
or changed registration all hold. The retained human-readable v51.2 table format
is deliberately closed; it does not pretend to be a generic query/raw-proto API.

Process-before/after retain fresh exact native and target identity checks and now
also check the owned capture client's PID/birth/cmdline. They accept forced-running
persist=1/LSM=1 with lazy either empty or 1, recording the actual lazy value. The
real registration is explicitly a pre-start observation, rehashed and bound to
the unchanged owner, not a newly queried in-session observation. No property is
written to satisfy this gate. The result says availability only and
`target_sampling_proven=false`.

The config removes target_cmdline because v51.2 accepts PID OR cmdline. It retains
only the fresh target PID; command line, UID, birth and APK remain host checks.
100Hz SW_CPU_CLOCK, BOOTTIME, userspace DWARF, kernel_frames=false, 16MiB DISCARD,
frame/sched/process sources, and all other configuration bytes are unchanged
apart from the new session label. This narrows the sampling scope.

The ordinary-input source only changes the two owned namespaces and adds the
753/library/APK literal assertions. Its loop and existing 1000x1600@421/r0 guards
are AST-identical. It still loads the retained immutable b13 helper modules for
their pure module/structural/context/streaming functions, not their historical
APP/DRIVER bindings. It consumes only the new actual binding/fit and new
process-before result; no historical Home screenshot is substituted.

## Limits and validation

The V4 failed property routes, failed lazy gate, zero target samples and 8104
reported NOT_IN_SCOPE skips remain unchanged. No measured inputs happened there;
idle target, permission failure and unwind failure are not established causes.
Registration and a running daemon can coexist with rejected configuration or
perf-event setup failure. Any future trace needs actual target samples/stacks,
scope/lifetime and measured-input correlation, and loss/error accounting before
capability or attribution claims. Cleanup success or export alone is not that
acceptance. No additional SQL, trace analysis, query or device call was made here.

37 exact-AST/synthetic host controls pass: 28 registration/state/binding/delta
controls plus 9 active-phase controls. The latter cover empty/1 lazy, unknown
lazy retention, foreign/restarted owner, dead capture, restarted target, changed
query bytes and stale registration. Original stop/restore/export/abort/init-stop
phase bodies and their functions are unchanged; the four-input loop is unchanged.
The fixture is a reduced projection of the already retained query format with
explicit origin hash in `validation.json`; it is not a fresh device observation.

The isolated outline experiment `93bea5f2` is separately WITHHELD/UNMERGED due to
the relayed delivered-outline cache-coherence blocker; no outline code is part of
this candidate or packet.

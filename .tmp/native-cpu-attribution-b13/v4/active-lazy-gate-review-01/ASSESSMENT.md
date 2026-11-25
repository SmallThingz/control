# Forced producer availability and the lazy property

**Source-only conclusion:** a prospective diagnostic may admit an exactly owned,
force-enabled real producer while `traced.lazy.traced_perf` is empty. That is a
service/producer availability contract, not proof that this target can be sampled.
The old V4 process-before failure remains failed; its receipts are not relabeled.
No controller/config change, host test, capture query or device call was made here.

The retained query `54ce966350672f34ac364082dae58abd1e1f111c73dec65de3070af5f8a2f3f7`
contains real producer ID 29 / PID 5074 / UID 9999 / `perfetto.traced_perf`, and a
`linux.perf` row linked to 29. The separate builtin `traced (1)` row is not that
proof. Current `readiness()` lines 88-90 only recognize `traced`/`traced_perf`,
so they match the builtin and miss the actual `perfetto.traced_perf` name.

The smallest prospective gate correction is to join the exact real producer
table row to its `linux.perf` source row by producer ID, require uniqueness, and
bind PID/UID to the attempt's exact native owner. Keep the existing fresh native
PID/birth/cmdline/UID, boot, target identity and config checks. Require running,
persist=1, LSM=1, known terminal enable and the existing exclusive capture/session
admission. Preserve and bind the owned capture-client/start receipt; a daemon
that stays running after the capture dies is insufficient. Record lazy verbatim;
only empty or 1 are recognized in this forced lifecycle, without writing it.
Unrecognized state, missing/ambiguous real source, restart, foreign identity,
or unknown command still holds. Do not silently substitute builtin registration.

The RC's persist=1 branch starts the service without a lazy condition. The real
PerfProducer's SetupDataSource is empty; StartDataSource handles configuration and
perf events independently of this property. The builtin producer separately tries
to set lazy=1 on setup and does not check that return at the callsite. This does
not explain why the actual OEM value remained empty, and is not a reason to write
the lazy or LSM property. The real descriptor advertises stop notification, not
start notification. Start can return after config parsing/rejection or perf-event
setup failure while registration and the process survive. Thus neither real
registration, lazy=1, nor background-start acknowledgment proves target stacks.

**Additional concrete scope correction:** v51.2 `ShouldRejectDueToFilter` rejects
explicit exclusions first, then accepts matching cmdline **OR** matching PID.
The existing target_pid=3019 plus QA target_cmdline is not an intersection. A
different PID with that same cmdline is a source-derived admitted case; no such
runtime occurrence is claimed. For the requested strict future single-PID scope,
use only the freshly bound target_pid in the sampling config and retain cmdline,
UID, birth and APK identity as host admission checks. This narrows scope and adds
no privilege. The old config and trace remain unchanged. The previous note that
all allowlists are evaluated must not be interpreted as AND semantics.

Keep the same 100Hz software CPU clock/BOOTTIME, userspace DWARF, kernel frames
false, buffer allocation, ordinary four inputs and loss accounting. No sample
acceptance threshold is removed. Actual target samples/stacks, retained error and
loss coverage, same target lifetime and measured-input timing must still be
established after an admitted diagnostic before attribution or capability claims.

The reported 8104 NOT_IN_SCOPE skips with none for PID3019, zero target samples
and no measured inputs prove neither target permission/unwind failure nor target
capability. Idle-target is only an unverified hypothesis. No analysis was rerun.
The independent 753 QA/full100 work need not wait for this source assessment.

Primary source bindings and exact line anchors are in `source-binding.json`.

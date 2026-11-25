# Native V4 cleanup finding and prospective fallback

The retained attempt restored successfully only after the coordinator's explicit
`ctl.stop traced_perf`. Both property-only attempts remain failed. The final
`restore-check-1/result.json` is `8e6d5994aee9860394f179e25605a3ccdfe254dc3305a51c1a7bb2401e247a42`:
properties exact, no native PID, general tracing stopped; native init state changed
from unset to initialized/stopped. This is cleanup evidence, not native sampling
or measured navigation acceptance. No phone operation was performed by this review.

Android 16 `Action::CheckPropertyTriggers` treats an absent other property as the
empty value. `PropertySet` has no same-value shortcut; synchronous persistence and
`PersistWriteThread::Work` both notify init. Thus neither absent-vs-empty nor
same-value suppression explains the observed failure under that source. The
saved RC hash `757876dc...41eb` defines a matching stop action for the retained
empty/empty/LSM1 state. The live OEM init's loaded action graph, execution path,
and binary identity are not established by reading that RC. Exact cause remains
unresolved; do not assert an OEM/init defect or an unloaded file as proven.

Both AOSP RC `stop` and `ctl.stop` dispatch `Service::Stop()` by service name.
Init controls its own process termination internally; "no direct PID signal"
does not mean that init stops without signals. The coordinator's retained
`root-owned-init-stop-01/init-stop.json` has terminal/drained exit 0 and empty
stderr; the later stop check proves settlement. Neither operation is replayed.

The new **host-tested cleanup derivative** is
`../b13-native-cpu-control-v4-init-stop-v2.py`, SHA-256
`7f8cb551352ee35cdcec3c0c7a1bd8d178e0298a47ec3c5fb8df023ec4628edb`.
It retains the original attempt path constants; it is NOT a new capture admission
and must not rerun the completed V4-01 namespace. A future full attempt still needs
an explicitly bound fresh namespace/config/fit and root admission. This work adds
only the separately invoked phase below; no device staging or execution occurred.

```text
python3 -B <reviewed-controller> native-init-stop '' <exact-binding-path> <binding-sha256>
```

This phase is eligible only after known terminal/drained normalization exit 0,
the attempt's captured owner/ready identity, capture absence/zero sessions in the
restoration receipt, and two fresh matching observations of general restoration,
the reviewed RC, native running/persistent-empty/lazy-empty/LSM1, and the exact
PID/UID/birth/command. It issues one named `ctl.stop`, records partial raw bytes
and unknown outcomes, and requires a separate existing `native-stop-check`.
Foreign/restarted producer, active lazy state, changed RC/LSM/boot, nonterminal or
failed normalization, and pre-capture ownerless aborts hold before this write.
There is no automatic fallback, property retrigger, direct PID signal, security
write, runtime cap, or retry. A pre-dispatch hold does not prevent later read-only
stop reconciliation. An actual unknown/nonzero init-stop outcome cannot be promoted
to completed fallback cleanup by the controller.

On observed settlement the existing property restore and final restore check stay
unchanged. `native-stopped.json` now distinguishes property normalization from
`init_ctl_stop` and binds the exact latter command receipt. Historical V4-01
receipts are not rewritten to use this new schema.

Capture configuration, all four ordinary inputs, producer/target checks, original
stop/restore/export functions and the lazy=1 process gate are unchanged. This is
**not a resolution of the separate active-source readiness hold**. The exact
1454-byte config `e10d0975...cba7` selects PID 3019 and QA cmdline, 100Hz software
CPU clock/BOOTTIME, userspace DWARF, no kernel frames and no duration/file cap.
The upstream scope evaluates all supplied allowlists. Retained registration shows
both builtin `traced` and real `perfetto.traced_perf` linux.perf sources. In v51.2,
builtin setup attempts the lazy=1 write but does not check its return here; neither
registration nor a background-start acknowledgment proves that write or samples.
There is no established reason to broaden targets or change privileges.

The coordinator's later relay reports zero target samples and 8104 NOT_IN_SCOPE
skips from one analysis of the failed trace; that analysis was not rerun here.
No native permission/unwind failure or target sampling capability is inferred.

Validation: 26 focused exact-AST/fake-transport controls pass. They exercise
successful one-dispatch cleanup, partial/unknown transport retention, known
nonzero/stderr outcomes, identity/state changes, no replay and mechanism binding.
All original functions except cleanup-receipt selection, and all old phase bodies
except stop-check metadata, compare AST-identical; the config hash is unchanged.
The earlier prospective derivative and its 23 passing controls are retained.
V2 fixes a newly noticed pre-dispatch-directory edge and adds three focused cases.
These are host controls only, not OEM/init or phone validation.

Primary sources (exact retrieved bytes and line anchors in review.json):

- [Android 16 action matching](https://raw.githubusercontent.com/aosp-mirror/platform_system_core/android16-release/init/action.cpp)
- [Property service](https://raw.githubusercontent.com/aosp-mirror/platform_system_core/android16-release/init/property_service.cpp)
- [Init control dispatch](https://raw.githubusercontent.com/aosp-mirror/platform_system_core/android16-release/init/init.cpp)
- [RC stop builtin](https://raw.githubusercontent.com/aosp-mirror/platform_system_core/android16-release/init/builtins.cpp)
- [Perfetto v51.2 builtin producer](https://raw.githubusercontent.com/google/perfetto/v51.2/src/traced/service/builtin_producer.cc)
- [Perfetto sampling scope](https://raw.githubusercontent.com/google/perfetto/v51.2/protos/perfetto/config/profiling/perf_event_config.proto)

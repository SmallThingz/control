# V4 pre-capture native cleanup correction

Use `b13-native-cpu-control-v4-abort.py` for a **new admitted attempt**. The
original V4 source and its 26-control receipt remain unchanged. No device
operation was performed for this correction. CLI, pending candidate bindings,
config, two cycles/four ordinary inputs and the normal capture sequence are
unchanged. No APK identity is invented for the pending b4 candidate.

The original source could not finish restoration after an acknowledged native
enable failed or the daemon never became ready: no native-owner receipt existed,
yet normal native-stop required it. A force-dispatch receipt then prevented final
restoration even when the property write was denied and the baseline was intact.

## Explicit pre-capture abort

This path requires all of the following from the same attempt: no capture dispatch
or capture-ready receipt; no established native owner; the original native-enable
command's **known terminal, drained** receipt; matching device/boot identity;
the reviewed absent native baseline; and completed general tracing restoration
with zero sessions. The enable exit may be zero or nonzero. An unknown/unreadable
enable outcome still holds and is never retried or rewritten as terminal.

1. Run the existing `restore` phase once after the known pre-start failure.
   Its original guards and general-tracing restoration are unchanged. If service
   settlement is pending, use fresh, explicitly suffixed read-only `restore-check`
   observations; their overall native result may remain false until this path ends.
2. Run **`native-abort` once**. It checks the exact OEM init hash, general tracing
   restoration, native service unset/stopped, lazy empty, LSM hook1, and native
   process absence. It repeats the native state and process-absence checks before
   selecting either branch below.
3. If persistent native enable is `false`, the entire native observation must be
   byte-for-value equal to the baseline. It records `no_effect_restored=true`
   with **no property mutation**. Proceed to `restore-check`.
4. If persistent native enable is `1`, it sends the reviewed normalization `0`
   exactly once and records only that command's acknowledged completion. Then
   use `native-stop-check` to observe persistent/lazy empty, service unset/stopped,
   hook1 and no native PID. An explicit new read-only suffix can observe later
   settlement; no fixed delay or automated retry asserts success.
5. After that accepted observation, `native-property-restore` rechecks general
   restoration, native state and PID absence before restoring literal `false`
   once. Finally `restore-check` must confirm exact persistent/lazy/LSM values,
   no process and general tracing restored. An initially unset service may finish
   stopped only with these explicit cleanup receipts; the result reports that
   initialized-stopped transition separately from byte-equal service restoration.

Example syntax, with the root's fresh exact binding:

```text
python3 -B b13-native-cpu-control-v4-abort.py native-abort '' ACTUAL_BINDING FULL_SHA
```

Never invoke this path after any capture dispatch or established native owner.
Running, unknown, foreign, restarted or newly appearing native producers hold;
the abort path has no direct process signal. Normal owned-process stop remains
unchanged. Each mutation phase retains its exclusive directory, raw streaming
files and unknown dispatch/terminal evidence; an interrupted normalization cannot
be replayed by this helper. No duration or file cap was added.

There is no atomic Android transaction between these read-only samples and the
property write. Exclusive root phone/profiler admission remains necessary;
concurrent unobserved foreign activity is not proven absent by host controls.
This path intentionally does not automatically reconcile an unknown command or
a daemon that established ownership and later died/restarted.

## Validation and scope

`run-01/result.json` records **34 passing controls**, zero failures/errors/skips,
0.174s. They execute exact selected source AST with a synthetic Adb transport;
the controller's main program is never imported or dispatched. They cover denied
and partial acknowledged enable, absent/uninitialized daemon, exact restoration,
two-sample changes, foreign PID, restarted owner, current/general/OEM drift,
partial raw transport evidence, exclusive no-replay and export rejection.

All original functions are AST-identical; only three existing phase bodies
change (`native-stop-check`, `native-property-restore`, `restore-check`). The
new phase and three helpers distinguish an explicit pre-capture cleanup record
from normal owned-daemon cleanup. Original capture start, owned trace stop,
general restore, native owned stop and export ASTs remain exact. Export still
requires the full native ownership/capture lifecycle; a successful abort is
restoration evidence only, never a usable trace or performance pass.

Generated synthetic per-command fixtures remain locally under `run-01/`; the
compact committed packet includes the test source, final receipt and raw test
stdout/stderr. No old tests, builds, profiler sessions or device operations were
rerun. Actual OEM permission, startup, sampling, unwinding and restoration still
require a fresh root admission and retained observations.

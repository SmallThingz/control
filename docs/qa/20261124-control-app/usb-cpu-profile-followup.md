# Partial CPU capture: policy failure and report-analysis plan

2026-11-24. **Diagnostic only; no performance acceptance.** This host-only review
read named, already-created RD receipts in `B/cpu-profile-capture-01` and the
earlier `B/profiling-capability-01`. It did not query the phone, poll the root
operator's sessions, start another profile or change policy. Root owns the full
workload/active-diagnostic archive. Original preflight and policy failures remain
retained. [Receipt/source index](usb-cpu-profile-followup.json).

## What the actual receipts establish

- The first command-line check held **before dispatch** on trailing NUL padding.
  Root retained it and narrowed the predicate to the exact first argument with
  exclusively NUL padding. This was not a failed or repeated profiler run.
- The single record returned exit **0**, recorded **14.983 seconds**, and reported
  **3,317 recorded / 347 kernelspace-lost / 0 userspace-lost samples**. Stderr also
  retained three `Error parsing trace property: Not a number: false` messages.
- `max_sample_rate` changed **100000 → 5000**; CPU budget **25** and mlock
  **516 KiB** matched. The preservation assertion failed. Root's separately
  recorded one-time restoration returned exit0; its readback exactly matches
  the original three-value JSON (SHA256
  `6524d55c58b82e6b7ddb792c789fb73f14c2f89ef3f8e61b3b8eb81d9386cc7b`).
  These receipts do not establish a four-value/paranoid recheck.
- Artifact metadata records **1,621,703 bytes**, SHA256
  `2e044cdf1f4f25dfb30e77f99ae318f736411be48b09040f97288a314b5d299c`,
  at `/data/local/tmp/control-usb-cpu-e4-20261124-01/perf.data`. It records
  UID/GID0, mode0644; root reports its enclosing new directory is root-only0700.
  The binary was not fetched or independently rehashed by this reviewer.
- Root reports QA PID27678 / UID11519 / start-ticks91636221 unchanged. Those
  identity receipts and the full d52 workload result remain separately owned;
  the partial profile cannot supply their acceptance.

The coordinator subsequently reports **15/15 post-cleanup comparisons true**,
full diagnostic JUnit time **154.739 seconds**, and three **NDK30 host simpleperf
reports**, each exit0/empty stderr. These later observations are coordinator
handoffs here, not an independent re-read of those reports. They do not repair
the lost samples or original policy-preservation failure. No additional capture
is requested. Report contents remain available for separate bounded analysis.

## Policy mechanism: plausible, not attributed

The earlier review covered simpleperf's explicit `CheckPerfEventLimit` and
`AdjustPerfEventLimit` branches. It did **not** establish that the system would
keep the global rate unchanged during recording. The actual failure supersedes
that pre-execution expectation.

Linux/Android common `perf_sample_event_took` independently measures sampling
interrupt cost and can lower the global sample-rate limit. Its threshold derives
from the global rate and CPU budget, not just the requested event frequency.
It updates the limit to a computed samples-per-tick value multiplied by HZ and
can emit an interrupt-duration warning. Thus requesting 400Hz does not rule out
a global limit reduction to a value still above 400. This is a plausible mechanism,
not proof that it caused this handset's change; the reviewed kernel revision is
not bound to the handset kernel.
[Kernel source](https://android.googlesource.com/kernel/common/+/dc762851444b32057709cb40e7cdb3054e60b646/kernel/events/core.c#600).

A distinct Android init action can apply `debug.perf_event_max_sample_rate` when
`security.perf_harden` changes. The available receipts contain neither a matching
kernel warning nor a property-transition record, so they do not distinguish
kernel feedback, a property action or another writer. Do not infer a writer from
the value 5000 alone, disable feedback, rerun automatically or relabel restoration
as preservation.
[Android init](https://android.googlesource.com/platform/system/core/+/refs/tags/android-16.0.0_r1/rootdir/init.rc#1263).

The stderr text matches libcutils parsing `debug.atrace.tags.enableflags` as an
integer; invalid `false` returns zero tags. That branch does not itself write perf
policy or establish why samples were lost. No trace property was changed here.
[Atrace parser](https://android.googlesource.com/platform/system/core/+/refs/tags/android-16.0.0_r1/libcutils/trace-dev.inc#141).

Actual help establishes available options, not executable source identity. The
record's log anchors (826/927) differ from reviewed Android16-r1 (840/930); exact
OEM binary/version binding is still absent from this review. Do not claim the
reference source exhaustively explains the device executable.

## Reports root can generate after terminal

The actual device `simpleperf report` help is 4,846 bytes, SHA256
`bceb66cef6851e2ceaff8d8a34aa1ab86b838a9430f567759334d9b0594e903f`,
with terminal0/empty stderr. It supports every option below. The original plan
used that device binary; root subsequently chose the NDK30 host reporter as noted
above. Keep the actual reporter identity distinct from the recording binary.
These templates read the recording, not a live process. Keep output private and record terminal,
size/hash and the source perf-data hash. New filenames must be absent.

```text
simpleperf report -i PERF_DATA --sort pid,tid,comm
  -n --print-event-count --raw-period --percent-limit 0 -o NEW_THREADS_REPORT

simpleperf report -i PERF_DATA --pids 27678 --sort pid,tid,comm,dso,symbol
  --children -g caller -n --print-event-count --raw-period --percent-limit 0
  -o NEW_QA_CALLGRAPH_REPORT
```

First inspect the full recorded PID/TID summary for inherited-process samples.
Then separate the main thread (recorded TID27678), observed RenderThread TID(s),
and instrumentation/worker threads. A subsequent `--tids` filter may use only
TIDs actually present in that recording. Preserve the unfiltered summary and
record each filter; never substitute a live process lookup.

The host analysis should report:

| Field | Interpretation |
| --- | --- |
| Recorded PID/TID/comm and sample count | Which recorded threads contributed surviving samples; names can change. |
| Module/build identity and resolved symbol | Distinguish app/library, ART/GC, HWUI/rendering and observer work using actual symbols. Leave unresolved frames unresolved. |
| Self and inclusive event weights/call paths | Descriptive evidence among surviving samples. Do not sum inclusive ancestor weights or convert them into causal time percentages. |
| Capture/phase clock relationship | Identify covered stages only where retained timestamps share a verified clock relation. The trigger marker alone does not prove exact stage overlap. |
| Loss, 8KiB stack limit and unwind failures | Missing work may be nonrandom; absent frames do not prove absent execution. |

Use matching existing symbols and QA mapping only if their identities are known.
Produce a small public list of observed hot paths and unresolved questions;
retain raw reports, stacks and mappings privately on phone/RD. CPU samples alone
cannot explain blocked time, GPU/compositor latency, a particular janky frame or
the untraced campaign. No new workload, profile retry, frequency reduction or
automatic policy change is part of this report-analysis plan.

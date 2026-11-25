# Conditional Java-attribution capture on b13

The actual b13 audit reports `shell_profileable=true`, `debuggable=false`.
[Android documents am profile for shell-profileable release apps](https://developer.android.com/guide/topics/manifest/profileable-element).
The [Android 16 shell implementation](https://raw.githubusercontent.com/aosp-mirror/platform_frameworks_base/android16-release/services/core/java/com/android/server/am/ActivityManagerShellCommand.java)
accepts sampling, streaming, clock and output-version options. OEM execution and
output compatibility remain unverified. Root alone may run this after fresh
ownership/idle admission; the current foreign-instrumentation hold is not waived.

Root's prospective recipe, with a freshly verified app PID/birth and unique
shell-writable output path:

```sh
/system/bin/am profile start --user 0 --sampling 1000 --streaming \
  --clock-type wall --profiler-output-version 1 "$FRESH_APP_PID" "$NEW_TRACE"
# Same two ordinary Settings/Back cycles; no instrumentation workload.
/system/bin/am profile stop --user 0 "$FRESH_APP_PID"
```

1000 is the sampling interval in microseconds, not a duration or file cap.
Stop explicitly after the natural end of the owned sequence. Before starting,
establish no competing profiler: [AppProfiler starts by stopping an existing
profiler](https://raw.githubusercontent.com/aosp-mirror/platform_frameworks_base/android16-release/services/core/java/com/android/server/am/AppProfiler.java).
Do not use a global stop or replace another owner's capture. Retain terminal
results and unknown outcomes; a successful shell return alone does not prove
the asynchronous application profiler produced a complete trace. Check the
actual header and complete stop/output before interpreting it; no silent retry.

The existing RD v49 processor, SHA
`6af6f87e6521eec186e74c68c0c6eeeeb557556e368d0e4f563be5ce5d9d936b`,
has an [ART method importer](https://raw.githubusercontent.com/google/perfetto/v49.0/src/trace_processor/importers/art_method/art_method_tokenizer.cc)
for streaming/nonstreaming records, wall/dual clocks and supported header
versions. Output-version selection is not proof of the emitted header version.
The importer rejects thread-CPU-only clocks and checks stream completion. It
interprets ART timestamps as MONOTONIC, so no direct BOOTTIME join or nearest
event alignment is justified without separately validated anchors.

Use the exact b13 mapping recorded by its sealed producer:
`/mnt/downloads/dev/ai/control/.worktree/settings-status-qa-rd/app/build/outputs/mapping/uiQa/mapping.txt`,
18,434,910 bytes, SHA
`0a087099b9c58c6109a6721193a2e6603d72dd43d6ae9c795c5b1997f5190f0d`.
No mapping payload was copied or recomputed here. Audit SHA
`e02822cffb2262f0f7e355de9b18897604718195e56ea699e9d3bfc38bc91677`
and handoff SHA `6ca2101e562c775d96421d6fe223a358ae9c3d9938b76532949dd6dad2512d68`
bind the source and mapping.

Sampling perturbs execution and may miss short calls. Use it to identify method
presence and repeated work, not to report an unperturbed speedup or exact CPU
share from reconstructed wall durations. Native RenderThread/GPU attribution
remains outside this Java-only step. No profiler command, extra processor query,
dependency download or device operation was run for this proposal.

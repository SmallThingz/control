# USB temporary enable, successful query, and restoration

Root's separate follow-up query succeeded after temporary standard property
enablement. It returned **7,740B**, exit0, terminal/drained, empty stderr, and
reported **zero tracing sessions**. The [original query output](raw/perfetto-query-enabled.stdout)
has SHA256 `d6f0aa2553170c5570de820377cdfcdf651eb08694f7fec27a6dc6b13cc545c0`.
All **69 original files / 16,895B** are preserved with exact hashes.

The named source is:
`/mnt/downloads/dev/ai/control/.worktree/e4c20fb-final-rd/.tmp/usb-qa-e4-20261124/external-capability-enable-01`

| Retained step | Actual outcome |
| --- | --- |
| Before | Persistent output `false\n`; all three service statuses `\n` |
| Set `persist.traced.enable=1` | Exit0; traced and probes subsequently report `running\n` |
| Enabled query | Exit0; zero sessions; registered FrameTimeline, ftrace, process-stats and package-list sources |
| Set `persist.traced.enable=0` | Exit0 |
| Restore `persist.traced.enable=false` | Exit0 |
| Final observations | Exact `false\n` restored; traced, probes and relay each `stopped\n` |

All seventeen commands are terminal and drained, with their dispatch records and
both streams preserved. The exact registered source names observed include
`android.surfaceflinger.frametimeline`, `linux.ftrace`, `linux.process_stats` and
`android.packages_list`. The raw human-readable query includes its warning and
color escapes; nothing was normalized or discarded. An enabled-period read of
`sys.trace.traced_started` was still blank and is retained without inventing a
new readiness gate.

Restoration means **exact persistent-property bytes restored and logical service
off observed**. Volatile `init.svc` strings changed from blank to `stopped`; this
is recorded, not treated as a byte-equality failure. The explicit0 stop preceded
restoring literalfalse, matching the trigger distinction in the
[actual metadata/init archive](../usb-external-capability-metadata-01/README.md).

Root reports no trace started, UI/input action or foreign-process control, and
reports the cooperative lease released. These scope/lease statements are
coordinator-reported; the directory contains no separate lease-release receipt.
The archivist read only these existing host files and made no device calls,
service changes, test runs or query replays. The checked sibling enable-script
path did not exist; this packet binds the actual per-command execution receipts.

This establishes successful point-in-time producer registration/query capability,
not a completed trace, qualified clocks/coverage, workload or performance pass.
The [initial failed query](../usb-external-capability-01/README.md) remains failed
and byte-identical. [Result](result.json), [validation](validation.json) and
[manifest](manifest.json) bind this separate successful follow-up.

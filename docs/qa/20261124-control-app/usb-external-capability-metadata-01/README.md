# USB tracing metadata before temporary enablement

This read-only attempt preserved `persist.traced.enable` as exactly `false\n`,
five other property outputs as exactly one newline, and ENOENT for both fixed
tracing sockets. The subsequently completed
[enable/query/restore follow-up](../usb-external-capability-enable-01/README.md)
is separate. The [initial failed query](../usb-external-capability-01/README.md)
remains unchanged.

All **33 original receipt/stream files / 13,363B**, plus the exact **1,965B
root script**, are archived byte-for-byte. Sources are the named RD directory
`/mnt/downloads/dev/ai/control/.worktree/e4c20fb-final-rd/.tmp/usb-qa-e4-20261124/external-capability-metadata-01`
and its sibling `external-capability-metadata-01.py`. The script is archived as
source evidence only; the archivist did not import or execute it.

| Observation | Exact output / outcome |
| --- | --- |
| `persist.traced.enable` | `false\n` (6B), exit0 |
| `init.svc.traced`, `init.svc.traced_probes`, `init.svc.traced_relay` | Each `\n` (1B), exit0 |
| `debug.atrace.user_initiated`, `persist.device_config.global_settings.sys_traced` | Each `\n` (1B), exit0 |
| `/system/etc/init/perfetto.rc` | 8,353B, exit0 |
| Both `/dev/socket/traced_consumer` and `/dev/socket/traced_producer` | ENOENT, `ls` exit1, 118B stderr |

All eight per-command receipts are terminal and drained. The original dispatch
records, timestamps and streams are retained. Root's overall script exit0 is
coordinator-reported; it does not replace the actual socket command's exit1.

The [actual init file](raw/perfetto-rc.stdout), SHA256
`54d04b15df7fabdc8d903c71c67d8f994e08a7231c32a88e6e8cd0be43bc6be0`,
declares literal `persist.traced.enable=1` actions starting traced/probes and
stopping relay, and literal `=0` actions stopping traced, relay and probes. The
enable action also declares directory creation. This file has no literal
`=false` stop rule. These are source observations, not instructions executed by
the archivist.

Restoration has two distinct facts: the original persistent property value is
`false`, while service state is volatile. After a service lifecycle transition,
the earlier blank `init.svc` outputs may become `stopped`. Preserve that actual
difference; do not require impossible byte-equality of volatile status or claim
that empty output originally meant the literal text `stopped`. The follow-up
records explicit stop0, exact property restoration, and final service status.

[Result](result.json), [validation](validation.json) and [manifest](manifest.json)
bind observations, hashes and archival checks. No new test framework, device
command, trace, setting or service mutation was performed by the archivist.
This metadata alone establishes neither capture nor performance acceptance.

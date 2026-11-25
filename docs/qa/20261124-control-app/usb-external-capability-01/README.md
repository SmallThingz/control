# USB external capture capability: original read-only attempt

The retained Perfetto query could not connect to `/dev/socket/traced_consumer`.
It exited1 with empty stdout and 202B stderr. This attempt establishes **no
capture readiness or performance acceptance**. The original error is preserved
in [query stderr](raw/perfetto-query.stderr), SHA256
`c6e4ec3ef0fce3e45b73d3c3ac5baea30c0f774f2539a42557fda53708dcf173`.

This compact archive copies all **33 original files / 9,159 bytes** from:

`/mnt/downloads/dev/ai/control/.worktree/e4c20fb-final-rd/.tmp/usb-qa-e4-20261124/external-capability-01`

All eight command receipts are terminal and drained. Their original unknown
dispatch records, no-retry flags, exit codes, stdout and stderr remain byte-exact.
The [manifest](manifest.json) binds every stored file; [validation](validation.json)
records original hashes and archival checks. [Result](result.json) is a derived
index, not a replacement for the raw receipts.

| Existing root command | Exit | Recorded observation |
| --- | --- | --- |
| `perfetto --version` | 0 | `Perfetto v51.2 (N/A)` |
| `perfetto --query` | 1 | Cannot connect to traced consumer; no producer inventory returned |
| `perfetto --help` | 1 | Usage text on stderr, 3,755B; expected help behavior reported by root, exit1 retained |
| `atrace --list_categories` | 0 | Advertises `gfx`, `view` and other categories |
| `getconf CLK_TCK` | 0 | `100` |
| `id` | 0 | UID2000 shell |
| `id -Z` | 0 | `u:r:shell:s0` |
| `pidof app.smallthingz.control.uiqa.cloud` | 1 | Both streams empty; no matching PID returned at this observation |

The exact argv and stream hashes are in the corresponding files under `raw/`.
The [selection receipt](raw/selection.json) binds the selected USB transport and
boot, and labels the operation `readonly_no_input_or_trace`. Root reports no
UI/input, trace, settings or service change for this attempt. At handoff, root
was researching standard service configuration and had not changed it. That is
a scope report, not an independently observed before/after service-state proof.

Version and category listings do not establish tracing permission, producer
availability, FrameTimeline coverage, clock alignment or usable output. The
query error alone does not identify its service/permission cause. `CLK_TCK=100`
is a process tick conversion value, not frame rate or profiling sample frequency.
The empty exact-package `pidof` result is not package absence or a whole-device
idle proof. `id -Z` is a context observation, not an enforcement-state query.

Archival work read only the named host directory. It issued no device commands,
tests, traces, process scans, service changes or retries, and did not evaluate a
workload or alter acceptance gates. A host archive assertion initially compared
an escaped newline literally; the corrected assertion and original failure are
recorded in validation. All raw source bytes remained unchanged.

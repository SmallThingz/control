# External navigation controller / trace reader contract v1

Owned controller output is a new private attempt directory containing:
`manifest.json`, append-only `ledger.jsonl`, `result.json`, and raw evidence files.
No trace-specific upid or layer mapping is invented by the controller. The
reader separately consumes capture/extraction/ownership receipts and the trace.

`manifest.json.schema = control-external-navigation-ledger-v1`:

- `attempt_id`, `pair_id`: nonempty bounded identifiers; `arm`: `baseline` or `candidate`.
- `controller_sha256`, `profile_sha256`, `admission_sha256`: exact source/input pins.
- `identity`: `package`, `apk_sha256`, `source_revision`, `library_revision`,
  `boot_id`, `uid`, `pid`, `process_start_ticks`, `clock_ticks_per_second`,
  `process_start_boottime_ns: {lower_ns, upper_ns}`, `task`, `activity`, `window`,
  `component`. Process birth comes from the bound process stat/tick rate, not comm.
- `transport`: exact USB `serial`, `usb`, `transport_id`.
- `caller`: `host_uid`, `device_uid`, `user`, `sdk`, `selinux_context`.
- `geometry`: `rect`, `density_dpi`, `rotation`, `display_id`, `screenshot_size`.
- `workload`: `{cycles:100, transitions:200, return_settle_ms:250}`.
- `policy`: exact shared A/B policy; `visual`: each arm's observed reference image
  descriptors and actual tap points. `performance_acceptance: false`.

Each ledger row has exactly these top-level fields:

```
seq, event, transition_id, cycle, direction, status,
boottime, host_monotonic_ns, evidence, detail
```

- `seq` is zero-based contiguous append order. `transition_id` is null for block
  events, otherwise integer 0..199; `cycle=transition_id//2`; even direction
  `home_to_settings`, odd `settings_to_home`.
- `event`: `block_start`, `guard`, `dispatch`, `ack`, `visual`, `settle`,
  `failure`, `block_end`. Multiple guard/visual rows are allowed; never deduplicate.
- `status`: explicit event outcome. `dispatch` is durably recorded as `unknown`
  BEFORE a possible submission; only a later `ack` with known drained shell exit
  settles command completion. It does not establish the destination screen.
  Successful guard/ack/visual/settle/block_start/block_end use `ok`; failure uses
  `held` or `unknown`. `ack.detail` has `exit_code:0,drained:true` on success.
  `visual.detail` has `state:home|settings`, `matched:true`, `stage:before|after`;
  only AFTER matches count completion (settings for even IDs, home for odd).
  Return-only `settle.detail` has `requested_ms:250,elapsed_host_ns>=250000000`.
  Guard detail has `stage:before|after`. Failed block_end, when obtainable, uses
  held/unknown; only a fully completed block ends with ok.
- `boottime`: null when unknown, otherwise `{lower_ns,upper_ns}` bounding the
  event with retained device `/proc/uptime` samples (decimal precision retained).
  `host_monotonic_ns` is freshness/accounting only, NEVER a direct trace join.
- `evidence`: array of `{path,sha256,bytes}` relative to the attempt; raw partial
  streams remain even when no terminal packet arrives. `detail` contains event
  data, including `exit_code`, `drained`, `state`, or fixed failure reason.

`result.json.schema = control-external-navigation-result-v1`:

`attempt_id`, `manifest_sha256`, `ledger_sha256`, `ledger_rows`,
`transitions_acked`, `transitions_completed`, `status` (`complete`, `held`,
`unknown`), `errors` (retained list), `unknown_outcome`,
`performance_acceptance:false`, `retry_allowed:false`.

Completion requires all 200 acked AND visually confirmed transitions and every
return settle. Failure retains the prefix and ends the arm; there is no resume,
repair, automatic retry or elapsed workload cap. Missing result/partial last
ledger line is incomplete evidence, never an implicit success.

`block_start` lower bound precedes first guard/visual/input; `block_end` upper
bound follows last visual/250ms return settle/final identity check. The external
capture must cover the whole uncertainty interval. All guard/screenshot intervals
remain included. A failure without an end clock leaves the boundary unknown.

Trace ownership is a SEPARATE `externalownership.json` receipt binding the actual
task/window/layer generation and validity interval to exact trace upid/pid/uid/
birth/machine. Do not infer it from a layer substring. Direct boottime comparison
requires explicit trace clock id6, same boot and verified machine; otherwise
report incomplete, with no invented conversion. No transition-to-frame-token
causality is claimed. Preserve possible/definite interval membership and all
unmatched/ambiguous/unknown rows. This document adds no performance acceptance.

## Capture-ready v2 amendment

The ledger/manifest/result schemas above are unchanged. The separate controller
input uses `control-external-navigation-capture-ready-v2` and exactly:

```
schema, ready, capture_id, profile_sha256, boot_id, clock_id, config_sha256,
max_file_size_bytes, buffer_bytes, max_duration_ms
```

`ready:true` requires root's actual capture-start evidence. `clock_id` is integer6;
`profile_sha256`, `boot_id`, and configuration SHA bind the selected arm.
`max_file_size_bytes:null` and `max_duration_ms:null` prohibit capture/workload
file or duration aborts. `buffer_bytes` is the actual positive integer allocation,
not a file limit; the pending template leaves it null until observed. No old
`duration_ms` alias or v1 fallback is accepted. Pascal's completed capture receipt
uses `control-external-frame-capture-v2` with the same three policy field names.
Its full-span, loss, truncation, natural-stop and flush checks remain required.
The controller does not start/stop Perfetto or inspect its config: the ready
receipt is an explicit upstream assertion, checked against actual trace evidence
by the external reader. Historical file-capped v1 remains in commit517e82f.

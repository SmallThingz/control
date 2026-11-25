# Minimal read-only USB capability handoff

Root alone issues this one command through the already verified, serial- and
transport-ID-pinned USB smart-socket shell (caller UID2000):

```text
/system/bin/perfetto --query
```

Retain exact argv, selected transport, stdout, stderr, exit and terminal/EOF.
This queries the service; it does not start capture. Require a known terminal0
and an unambiguous producer listing containing all selected sources:

- `android.surfaceflinger.frametimeline`
- `linux.ftrace`
- `linux.process_stats`

Unsupported, denied, unknown or incomplete output holds this route. Do not start
a trace, retry automatically, switch caller or substitute a producer on that
result. No query was executed by this preparation lane.

The producer list proves neither actual packets nor SQL schema, clock6, process
birth, loss or window-to-layer ownership. Pascal's external reader checks those
against the actual trace and separate capture/ownership receipts. A missing
exact process birth or owned-layer expected row remains incomplete; no nearest
token, layer substring, PID-only identity or deadline substitution is supplied.

Before either arm, use root's existing bounded normal-fit/metadata route to bind
the current normal Home task, Activity, window, PID/UID/start ticks, boot, caller,
geometry and actual two stable screenshots/tap points. Existing runtime reads
are declared in `usb_backend.py:USB.guard` and `sample_clock`; this document adds
no second probing script. Shell readability of the exact QA PID's stat/status,
`/system/bin/getconf CLK_TCK` and `/proc/uptime` must be observed, not inferred
from verified root capability. Failure holds; no su fallback. No broad process
scan or other process identity is needed. The historical task37219 is not a
new-task identity. An absent baseline install/normal fit stays pending.

When these facts are available, root fills the private profile and explicitly
selects the same dispatch-age/visual policy for both arms. Reference PNGs must
decode and have stable exact full-content pixels; no post-result pixel masks or
tolerances. Allow for 400 full screenshots plus metadata per arm on RD; the
historical image size suggests roughly1GB, not a quota or stopping threshold.

Root owns full-span capture start/stop. The declared config streams to storage;
omit file-size and duration abort settings. Record the actual positive buffer
allocation separately (16MiB is allowed), and use capture-ready v2 with null
`max_file_size_bytes` and null `max_duration_ms`. Preserve the actual start,
natural completion or explicit owned stop, flush, producer continuity, losses
and all storage/transport failures. Buffer allocation does not bound total
recording size or justify truncation. No policy/sysctl changes are supplied.

`controller.py check` is host-only input verification, not this USB capability
probe. It requires genuinely filled profile/admission/capture-ready inputs;
do not mark `ready` or qualification true to get past it. Once capture is ready,
root issues a fresh admission and uses the exact check/run argv in RUN.md.
The 60s admission is a first-dispatch freshness rule, not a workload cap. All
200 transitions, screenshots, guards and return settles remain inside the
declared block. Unknown outcomes end the arm with retained evidence and no retry.

The first baseline/candidate pair is diagnostic. The actual903/06 instrumented
p95 failures stay failed. A later decision uses the normal-input endpoint's
coverage and justified budgets; it does not inherit an old pass or require an
automatic twelve-slot rerun. No runtime or performance acceptance is claimed.

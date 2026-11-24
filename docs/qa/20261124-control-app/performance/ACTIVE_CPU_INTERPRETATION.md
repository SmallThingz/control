# Active CPU interpretation: pre-capture amendment

Amendment ID: **control-active-cpu-per-cycle-v1**.
Recorded **2026-11-24 13:35:06 UTC**, following root's explicit decision in this
session. Root reported **zero actual app performance captures** at that decision.
This is a pre-capture clarification, not a threshold selected from measurements.
No physical measurement was generated, inspected or used to choose this rule.

## Binding and unchanged inputs

This amendment applies to the five paired `perf-active` invocations per arm in
the frozen [PHYSICAL_WORKLOAD.md](PHYSICAL_WORKLOAD.md) v2 plan. It changes only
the active CPU cost estimator and the applicability of equal-duration matching.
The workload document, collector, Android harness and its frozen source inventory
are not modified. The defining bytes are:

- Original v2 workload document SHA-256:
  `73fca8dfc6718641a88d6fed2d435c0d4b9119ab64dc9fd3f93fad6b5e723bc4`.
- `ControlPerfMetrics.java` SHA-256:
  `1a48573b8f0c51318f9b4f3cceeb53e382780e9c160e81525811232322cc851e`.

The campaign manifest must explicitly bind this amendment's exact bytes as
`protocol.active_cpu_interpretation: {"path": "<relative owned path>",
"sha256": "<full SHA-256>"}`, alongside `protocol.workload_document` and
`protocol.collector_source`. The analyzer pins the approved amendment digest and
the two defining digests above. A hash-valid unrelated document cannot activate
the rule. A supplied but wrong/unavailable artifact is invalid, not a fallback.

Without the amendment entry, prior analysis behavior remains: active CPU-rate
comparison retains the adapter's conservative one-T duration check, and a
duration mismatch is insufficient. The new interpretation is never inferred
from an analyzer upgrade, file presence, measurement values or a passed result.
Keep the amendment and manifest in root's pre-capture registration archive before
the first actual run. Hash verification establishes identity, not independent
proof of registration time; root owns that chronology/provenance receipt.
Do not attach this amendment retroactively to previously captured/unreviewed
campaigns or rewrite old reports. This session's registration precedes all actual
app performance capture by root's explicit zero-capture statement.

## Why the clarification is necessary

The original [FORMAT.md](FORMAT.md), line 100, broadly said CPU block durations
must match within one refresh period T. The original [analyze.py](analyze.py),
lines 460–464, applied that check only to `steady` and `idle_*`; its CPU-rate
estimator had the same kind restriction. V2's active section, lines 55–64, named
CPU-ms/wall-second and duration/configuration matching but did not explicitly
specify one T for fixed completed work. Adapter commit `4f38661` extended that
broad wording conservatively to active blocks; `00662a4` documented the ambiguity
and added descriptive work-normalized cost. Root now resolves it before capture.

Let C be total measured main-process CPU milliseconds, N verified completed
cycles, and W actual elapsed wall seconds. For each independent pair i:

```
active cost_i(role) = C_i(role) / N_i(role)
cost_ratio_i = active cost_i(candidate) / active cost_i(baseline)

elapsed_ratio_i = W_i(candidate) / W_i(baseline)
rate_ratio_i = (C_i(candidate) / W_i(candidate))
             / (C_i(baseline) / W_i(baseline))
```

With equal N, `cost_ratio_i = C_candidate / C_baseline`, and
`rate_ratio_i = cost_ratio_i / elapsed_ratio_i`. Faster completion can raise CPU
rate while using less CPU for the same work. Slower completion can lower CPU
rate without reducing CPU cost. Wall duration is therefore an outcome of these
fixed-work blocks, not a quantity to force equal by padding or filtering.

## Approved active criterion

For **each case separately** (`navigation-100`, `settings-edit-100`,
`theme-draft-100`):

1. Require exactly **100 completed cycles per arm per invocation**, exact expected
   category/action counts and state/snapshot completion, matching the unchanged
   workload. Navigation has 200 actions, settings edit 300, theme draft 200.
   Partial or unequal work fails cost eligibility; no division by a smaller
   completed subset, extrapolation, survivor selection or pooled mixed-case cost.
2. Use the same five independent paired invocations in order **AB, BA, AB, BA, AB**.
   The observation unit remains one complete paired block, not each cycle,
   polling tick or correlated case. Form five candidate/baseline **CPU-ms per
   completed-cycle ratios**. Nonpositive baseline CPU makes the ratio insufficient;
   there is no epsilon replacement.
3. Apply the same exact-binomial upper confidence bound for the population median
   paired ratio, coverage **at least 95%**, and the same **1.10** numeric budget.
   At n=5 the upper bound is the maximum of the five ratios, coverage **31/32**.
   The observed cost criterion is within budget only if that upper bound ≤1.10.
4. **Do not require paired active durations to match within one T.** Report actual
   elapsed times and their ratio as independent outcomes, without adding an
   elapsed-ratio acceptance threshold. The existing per-action latency gate stays.
5. Continue reporting actual CPU-ms/wall-second, its paired ratios and descriptive
   statistics. Under this amendment CPU rate is descriptive, not an additional
   active acceptance gate. CPU/action remains an amortized diagnostic, not a
   separate cost gate or attribution to individual action categories.

CPU includes the entire measured block and its observer, scrolling, settling and
sampling overhead. Nothing subtracts observer CPU or idle time after measurement.
Record raw counters, durations and exact work counts for independent review.

## Preserved limits and other cohorts

One-T duration matching remains applicable to **timed steady/idle** CPU comparisons.
The one separate full `perf-record` capture per arm remains a descriptive
ten-minute UI-idle pair, with no five-pair CPU bound; its active prefixes remain
archived outside the five active pairs. No cohort, pair order/count, sample count,
frame/latency/memory gate, thermal/configuration requirement or failure policy changes.

Missing/mismatched configuration, capture loss, wrong source/APK/process identity,
incomplete attempts, duplicate/replacement slots and failures continue to block
eligible pooled comparisons. Independence/exchangeability and observer-calibration
limits remain. Qualifying the narrow observed numerical cost does not establish
physical presentation, IME latency, retirement/plateau, connected transport,
cold/ready-Home launch or full application readiness. All physical/IME/whole-app
acceptance flags remain false until their separate evidence exists.

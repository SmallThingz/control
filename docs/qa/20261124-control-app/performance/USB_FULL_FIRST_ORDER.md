# Separate explicit USB full-first schedule

This amendment follows the root-requested order, independently of the exact USB
profile extension. Legacy `planned_slots()` and its default CM ordering are
unchanged. No measurement, loss, snapshot, CPU, PSS, deadline, presentation,
workload-cycle or acceptance gate changes here.

The manifest opts in with both fields below, in addition to the explicitly bound
[USB v4 observer profile](USB_V4_PROFILE.md):

```json
"campaign_order": "control-usb-full-first-v1",
"campaign_order_registration": {
  "path": "registration/usb-full-first-order-registration.json",
  "sha256": "7efdbfb0a19b2b146365bb4da868be3e12332d22c72b5334faf8f8f9062a6506"
}
```

The path is illustrative and must name the exact regular, non-symlink file below
the evidence root. [The supplied registration](usb-full-first-order-registration.json)
is 1,467 bytes. Its exact schema is:

- `schema`: `control-usb-campaign-order-registration-v1`.
- `campaign_order`: `control-usb-full-first-v1`.
- `slots`: exactly twelve objects containing only `sequence`, `mode`,
  `pair_index`, `role`, as listed below. Integer types are exact; boolean or
  floating-point substitutions do not match the registered document.

| Sequence | Mode | Pair index | Role |
| --- | --- | --- | --- |
| 0 | perf-record | 0 | baseline |
| 1 | perf-record | 0 | candidate |
| 2 | perf-active | 0 | candidate |
| 3 | perf-active | 0 | baseline |
| 4 | perf-active | 1 | baseline |
| 5 | perf-active | 1 | candidate |
| 6 | perf-active | 2 | candidate |
| 7 | perf-active | 2 | baseline |
| 8 | perf-active | 3 | baseline |
| 9 | perf-active | 3 | candidate |
| 10 | perf-active | 4 | candidate |
| 11 | perf-active | 4 | baseline |

The full mode retains its required 600,000 ms idle phase. Each active mode retains
all 100 navigation, 100 edit and 100 theme cycles; no full-mode active prefix is
pooled into the active cohort. The existing attempt IDs, nonce/source/artifact
bindings and actual-start authorization belong to the separately bound driver
manifest. They are not extra registration fields. This descriptor is an analysis
order registration, not device authorization or a performance result.

The analyzer checks the descriptor hash, exact document content, explicit v4
contract and exact USB observer profile. It then checks the global 0..11 sequence
and the separately prescribed order within each mode. An offset sequence or
full-last order is not silently repaired. Missing/duplicate slots, duplicate
IDs/sequences, pair adjacency and original failed attempts retain their existing
gates. A global order mismatch blocks both modes' comparisons. No automatic retry
substitution or surviving-attempt selection is introduced.

Omitting both new fields preserves legacy behavior. Supplying a registration
without its selector, an unknown/null selector, a missing/misbound descriptor,
or a CM profile with this USB selector is invalid. The single-attempt diagnostic
API is unchanged by this amendment and requires no fabricated schedule.

[Six schedule-only controls](usb-order-validation/result.json) pass with exit 0,
unittest time 0.011 s. They cover the exact new sequence and unchanged legacy
default; missing/wrong profile, selector and hash; coherently rehashed role/mode/
sequence/pair/schema/type changes; full-last ordering; missing/duplicate/offset
attempts; and preservation of original failures on invalid registration.
Attempt processing is mocked only in these explicitly synthetic ordering tests;
empty metric contexts cannot yield performance acceptance. No recorder dataset,
actual diagnostic, suite or device is rerun.

[AST preservation](usb-order-validation/gate-preservation.json) verifies that all
17 prior functions except `analyze_campaign`, and all prior constants, are
unchanged from profile-only commit `19c9ca43449233bd70f0f43b301c5589364ca438`.
The added `registered_slots` function implements the explicit opt-in. This
schedule amendment requires its own review; profile-only clearance does not
implicitly clear it.

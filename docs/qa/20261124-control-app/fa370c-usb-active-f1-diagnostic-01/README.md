# F1 / observer9b USB diagnostic — actual result

**All three absolute p95 frame-overrun gates fail.** The whole-class workload
reported two JUnit tests passing in 147.738 seconds, and the file-only endpoint
reader returned 14/14 true. Strict structural checks found no issues or failures,
but this single unpaired diagnostic is not performance or production acceptance.
It contributes no campaign slot.

| Workload (100 cycles each) | Frames | p95 overrun, ms | p99 overrun, ms | p95 ≤ 0 ms |
| --- | ---: | ---: | ---: | --- |
| Navigation | 478 | 35.184874 | 40.549632 | FAIL |
| Settings edit | 1161 | 9.906960 | 15.373556 | FAIL |
| Theme draft | 1149 | 11.101611 | 20.053203 | FAIL |

The unchanged p99 limit is 16.666666666666668 ms; only Settings edit is within it.
The retained [strict result](analysis/result.json) records 4,529 rows, 2,800 frames,
301 snapshots and 1,409 events across eight complete blocks. All 100/100/100
cycles completed. Recorder loss/error counters, duplicate IDs, unknown IDs and
unattributed callbacks are zero. No callbacks were deduplicated or reassigned.

The target was signed app
`e0477f3824f6d75fea817844c328527701163b0003fe84be5ac483d495b61e53`,
Control `fa370c215c4c441ea05ada59a601b2ed08c8e484`, library
`a0e6cc74e6a5b16e4a4717e614d08aadab02ba88`. Observer
`9b752d1cc2ad53cd0ec13a736d34eb35631da5462e5b267c3be1a68c88ba6f6f`
retained its separate adff/e17 build provenance. Driver7db and runtime profilef749
ran the full `ControlPhysicalPerfTest`, `perf-active`, at 1000×1600, 421 dpi,
rotation0/display0. Root supplied the fresh F1 visual-fit attestation and admission;
the [fit receipt](receipts/fit.json) retains its provenance. This archive does not
independently repeat the visual inspection.

Root reported the native stream closed with terminal exit0 at 00:13:45 UTC on
2026-11-25. [Terminal](receipts/terminal.json) records known shell exit,
launch consumed and no driver errors. The raw stdout is 4,263,337 bytes, SHA256
`bf3e420eb2ead21b6ef42c378c0a719839e2c7711dd580faccd6c6f79b11f346`;
stderr is empty. The reader retains the exact `OK (2 tests)` and terminal-code
summary. It does **not** validate two expected method names or paired method
start/pass events. Endpoint equality is bounded to the retained samples, not
continuous device-state observation.

The [initial root comparison](receipts/root-first-offline-comparison.json)
preserves the failed whole-public-dictionary assertion. Collection timestamps
and QA dump volatility changed; the subsequent comparisons use f6's canonical
device and production projections and are true. The
[14-check result](receipts/root-reconciliation-f1-reader-01.json) is unchanged.
Its [ea4 reader source](source/validate-root-result-f1-ea4f0044.py) is a new reader
mapping the historical f27 result keys. The original executed f27 validator
command was unavailable; no exact old-command diff is claimed.

Source review identified an ea4 JSON parser gap: valid `1e999` and `-1e999`
numeric tokens can overflow to infinity despite its `parse_constant` rejection.
The separate [actual-input scan](followup/reader-input-json-scan.json) found no
floating numeric tokens, nonfinite values or duplicate keys in the eight JSON
inputs used for this result. This bounds that defect for these retained inputs;
it does not repair the original reader or alter its result. Any corrected reader
is a separate revision. Neither the reader nor the strict analysis was rerun.

Exactly one decoder invocation and one `inspect_attempt` invocation produced
these receipts after root's terminal/EOF authorization. Decoderaf2 exported all
five payloads. Analyzer2aa1 and exact F1 observer profile308e were staged and
hash-bound; the metric, parser and order modules were unchanged. The single
analysis invocation, source adaptation, terminal and before/after descriptors
are retained under `analysis/`. All inputs were unchanged across analysis.

The descriptive comparison with the earlier f233/9b diagnostic has p95 changes
of −0.511248/+0.689254/+1.094331 ms. These are different-app, unpaired single
diagnostics that include observer and scheduling cost. They do not establish
causal F1 improvement or regression. The earlier result, including its two
unattributed callbacks, remains unchanged. Root selected combined bd555487/a0
with observer06 for the next measurement, contingent on its exact signed
artifact and fresh proof; no intermediate F1/06 workload was run here.

Canonical RD attempt:

```text
/mnt/downloads/dev/ai/control/.worktree/e4c20fb-final-rd/.tmp/usb-qa-e4-20261124/active-f1-diagnostic-01
```

Decoded files remain in `export-inspection-01/control-perf-export-157m_zou`;
the full strict output remains in `strict-analysis-f1-2aa1ff-01/strict-attempt.json`
(292,834 bytes, SHA256
`30c90bf782abd786772f6216b5bda8b62763a4d785580347bb58bac47815ec85`).
Raw stdout, records, workload, screenshots and full strict output were not copied
to this archive. [Transfer manifest](transfer-manifest.json) binds every retained
small original and every large RD-only artifact. The compact transfer was
22,541 bytes, SHA256
`a203ac2430d270b5111acc68d3a0f497bedd53103cece6bd0e46b255d73aa043`.
Archive verification reads only these small files; it does not decode, analyze,
run instrumentation, query a phone or change qualification gates.

# Separate finite-number parser correction

`validate_root_result_f1_v2.py` adds `math.isfinite` through `parse_float`, so
valid JSON numeric tokens `1e999` and `-1e999` reject with `nonfinite_json` at
any nesting depth. The original `validate_root_result_f1.py` (ea4f0044) and its
eight-control receipt are unchanged. Only the math import, finite-number helper
and parser hook differ; all existing functions except `load` have identical ASTs.

The same six focused controls were executed against both revisions, with network
and child-process creation forbidden inside the test. The original reports four
passes and two failures, one for each overflow sign. The corrected revision
reports six passes in 0.002 seconds. Nested finite values, nonfinite constants,
duplicate nested keys and the object requirement are covered. Original failure
and fixed stdout/stderr/results/fixtures are retained separately in
`json-controls-02-original/` and `json-controls-03-fixed/`.

Kant independently reviewed the source delta and retained controls without
rerunning them. Exact receipt: `overflow-v2-independent-review.json`, SHA256
`70a78483e6d90b30fb0b4a40bdaf82149bd3fdda9207960f68345bb6e5bec0ed`.

This correction was not run against the actual F1 recording or staged for a
device operation. The actual ea4 result, decoder and strict analysis remain
unchanged. The separate actual-input scan in the F1 archive found zero floating
numeric tokens and no nonfinite values or duplicate keys in its eight JSON
inputs, bounding the parser defect for that specific result.

Both revisions check the JUnit **summary only**: one `OK (2 tests)`, one successful
instrumentation terminal code and absence of three failure prefixes. They do
not validate fixed method names or paired start/pass events. No such claim is
made by the archived fourteen-key result. This patch changes no runtime gate,
metric threshold, campaign status, source/profile pin or actual result.

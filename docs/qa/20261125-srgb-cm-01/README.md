# CM sRGB candidate: actual numeric tests and narrow UI smoke

Actual CM execution passed on Control `7530138778fd37429fe5d9f00834b32426edfd2e`
and NativeUI `7e4b0c382d255d4251e60c81306c35a2eeb1977d`.
See [outcome.json](outcome.json) and [the complete JUnit transcript](receipts/code/srgb-7e-01/stdout.txt).

| Operation | Actual result |
| --- | --- |
| Inactive QA update | b4 `1037856f…` → `d3e8eef4…`, 34,552,153 bytes, UID10716 preserved; exit0, 12 preservation checks true |
| Fixture replacement | `95724a2d…` → `e0553260…`, 16,080,553 bytes, UID10743 preserved; same8f5 signer, one `pm install -r`, exit0, 12 checks true |
| Three numeric methods | Exactly three named successes, `OK (3 tests)`, instrumentation−1, command/driver exit0, 0.067s, empty stderr |
| Numeric endpoints | QA/production/listener samples equal; boot, density, focus, font scale and display size equal |
| New QA Home/Settings | Actual task8889; one normal resize, readable wider/shorter Home and Settings; one Settings gear tap, no settings edited |
| Cleanup | One task8889 removal, later read-only absence reconciliation; Reverb task8887 restored, 12 checks true, changed QA files empty |
| Return | All 12 processes terminal and drained to closed empty EOF; explicit CM claim release, native messages1673/1674 |

The exact methods are `SrgbLuminanceAndroidTest#everyRuntimeTableEntryMatchesTheOriginalChannelBits`,
`#fullArgbLuminanceMatchesOriginalBitsAcrossRepresentativeColors`, and
`#alphaIsIgnoredForEveryPrefixAcrossRepresentativeRgb`.
The earlier two spacing methods were not rerun. Scoped fixture-instrumentation
absence was observed before check, replacement and instrumentation. Previous
owned fixture jobs had known terminal outcomes.

QA was updated first; the fixture replacement bound and verified the new QA hash.
Newton's final replacement source is `68bc2a64c694a08f140f24caf73b3f5b2076ab521cd77197f4c038de4ad703e2`;
the driver is `d5a6a3ab4fd95ca158e5974601f50624cd416c0b90aa3e38e95adc3f0ce69f39`.
The sealed derivative changes seven bindings and its module docstring; functions
remain identical to the reviewed preparation. The retained 17/46 host controls
were not repeated. Operator sources and exact hashes are included in this packet.

The fresh UI observation used display0, rotation0/identity, density464, logical
bounds `[64,350,1624,1570]` (1560×1220), physical frame `[64,350,1156,1204]`
(1092×854), observed scale0.7. Home's Settings, Android and Start controls were
visible. Settings opened normally, with readable Theme controls and its normal
scrolling content. No Provider selection, Apply, Start, credential issuance or
authentication flow was repeated. Private screenshots remain on the phone;
only descriptors are included:

- Home PNG: `3f60e53b595a5cdd06eaa7862b12c918248930a327437bc10d09db85d535b8c2`.
- Settings PNG: `76d5d114866cbea92c08fd8b1a5d598a9ac224b1419c3d4027c5943513f00de7`.

The initial close wrapper returned1 because its immediate sample still contained
the departing task/window. The single removal itself returned0 and caller focus
was restored. A separate read-only reconciliation returned0 with all QA activities
and windows absent. No removal was replayed. The first read-only export also
returned1 for an incorrect filename; the source-confirmed filename correction
exported the existing receipts without repeating an install or test.
Both original failures are retained in [preserved-failures.json](preserved-failures.json).

This establishes headless Android numerical equivalence and the stated narrow
Home/Settings smoke, not performance, full provider/MCP or active recovery
acceptance. Preservation comparisons are endpoint samples, not continuous
isolation. Earlier direct07, IME and strict performance failures remain failed.
The prospective mounted outline tests were not run; their floating-only protocol
is a separate pending task. No global font/density/rotation setting, production
app, credential or authorization ledger was changed.

This disjoint public packet is ready for root's serialized commit. No main/index
commit was made by the CM operator. Private transport contexts, proofs, raw UI
hierarchies, screenshots and full device dumps are excluded.

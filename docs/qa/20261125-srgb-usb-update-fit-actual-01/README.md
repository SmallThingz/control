# Source 753 sRGB USB actual update and floating fit

Compact host-only archive of the completed sRGB inactive update, readable owned
fit and closure. Existing archives and relocation receipts remain unchanged.
Full100 belongs to a separate fresh admission and is excluded. No source-proof
or preparation-control checks were rerun.

P is `/mnt/downloads/control-usb-srgb-update-fit-prep-20261125-01`.
B is `/mnt/downloads/dev/ai/control/.worktree/e4c20fb-final-rd/.tmp/usb-qa-e4-20261124`.
The three root attestations were read after `P/root-fit-attestation-01` appeared;
their hashes match root's sealed handoff and their original bytes are retained.

| Saved outcome | Evidence |
| --- | --- |
| Check | `readonly_compatible`; 8/8 checks true |
| Stage | `staged`; 8/8 checks true |
| Install | `replacement_verified`; 7/7 checks true; saved install terminal 0, drained, `Success` |
| Fresh owned fit | task 37363 / activity 70808022 / window 3f59336 |
| Settings / lower scroll / Back / close | all four saved action terminals 0 and drained |
| Close | `owned_task_closed_and_samples_restored`; root terminal chunk 7548 |

[Update projections](evidence/update.json) bind the b4 predecessor
`1037856f948024f5040f8ac4d6b29741d91a9a0f9b23a49bfbf747bd7a55d2c8`
to sRGB candidate `d3e8eef41bdec5c3f07b9323b3bad8417de0d38e781acd29c575086f9deee52f`
(34,552,153 bytes), actual source `7530138778fd37429fe5d9f00834b32426edfd2e`,
library `7e4b0c382d255d4251e60c81306c35a2eeb1977d`. QA UID 11519, observer06
and UID 11522, production samples, caller, IME, device identity and external
activity hash are preserved by the retained scoped comparisons. Root reported
observe/check/stage/install wrapper exits 0; the exact root journal separately
records install chunk 7489 and `replacement_verified`.

[Fit/closure projections](evidence/fit-and-closure.json) retain 1000x1600 content,
421 dpi, rotation 0, display 0, bounds `[40,300,1040,1900]`. Fresh context hashes
match every continuation. Exact caller Reverb task 37175, activity 49513882,
window a5de599 is restored. All 14 semantic checks in the sealed postcheck
receipt were recomputed from saved before/after records. The raw registry hash
differs; `raw_qa_registry_sha256_equal=false` and
`raw_whole_dump_preservation_claimed=false` remain preserved.

## Preserved host mistakes

[The hold record](evidence/host-holds-and-handoff.json) retains both mistakes:

- Chunk 7495 supplied `before.json`, `guard.json`, `owned.json` keys. The
  `pinned_context` key-set guard rejected them with `context_keys`, exit 1,
  before device admission or action-phase creation. The expected keys are
  `before`, `guard`, `owned`. Root reports one corrected invocation at chunk
  7496; the sealed journal records its Settings terminal at chunk 7497.
- The read-only image lookup used missing `settings.png`, then the existing
  `screen.stdout`. No screenshot or input was repeated.

These failures were not erased or converted into successful attempts. No
standalone traceback artifact is invented; failure provenance is the sealed
root journal and explicit root handoff. Source order was inspected as text;
no helper was imported/executed and no guard or source-proof test was rerun.

## Sealed root visual attestation

| Exact original receipt | SHA-256 |
| --- | --- |
| [manual-fit.json](evidence/manual-fit.json) | `023bdf4a62015036614d2c4a16c577e16106caeb564a7c2137773d1fd8310551` |
| [root-postchecks.json](evidence/root-postchecks.json) | `d644099f57090c7a9f4cd0c4627ddcbb6c23f3c895099f89eb58ce2249443258` |
| [root-journal.json](evidence/root-journal.json) | `e9e8e10d20c4637cfb811a538ff42e821eff289963364a862f64211961ffd18a` |

**Root individually viewed Home, Settings, lower fields and returned Home.**
Root reports readable controls, separated Provider labels, empty Tunnel ID and
Runtime key placeholders, normal notification Allow retained and current
Settings checked, Request notifications OFF and Built-in browser selected.
No Start, Apply or credential input was sent; the foreign microphone explanation
sheet remained untouched. All four original image hashes and byte counts match
the attestation, which also binds the postcheck hash. This archive lane did not
view images or inspect UI; visual findings are explicitly root-attributed.

Root reports fit claim `dfb` released true, with shared custody continuing.
No actual fit-return message is claimed. The later full100 start is a separate
fresh admission, not a fit return or shared-custody release. The sealed journal's
`full100_not_yet_started=true` remains its historical snapshot; no full100
artifacts, inputs, results or analysis are included here.

## Integrity and limits

[Preparation history](evidence/preparation-history.json) preserves existing
source-proof/control receipts as history, including their original false
device/runtime/fit flags and producer runtime/production acceptance flags.
Original unknown dispatch receipts remain unchanged beside their later saved
terminals. Machine fit/onboarding/closure claim flags are not rewritten by
root's separate manual `onboarding_complete=true` report;
`performance_acceptance=false` remains intact.

[Integrity](integrity.json) verifies update/admission chains, fresh context
pins, scoped comparisons, saved terminal results, sealed attestations and image
hash bindings. [source-manifest.json](source-manifest.json) binds 63 selected
original files totaling 7,740,471 bytes, stable on recheck. [manifest.json](manifest.json)
hashes archive payload files and excludes itself. Only the three compact root
attestations are copied verbatim; remaining evidence is allowlisted projection
or hash-only.

No phone/device/ADB/UI/process-control calls, builds, reruns, protected-PID
inspection/existence/signals, broad process scans or runtime/deadline caps were
performed. No raw PNG, private UI/device dump or APK enters Git. No source-proof
controls were rerun. Public checks are point samples, not continuous isolation,
private-data preservation or migration qualification. No full100, performance
or production acceptance is inferred. Original RD evidence, main, prior archives
and other worktrees remain unchanged; nothing is pushed.

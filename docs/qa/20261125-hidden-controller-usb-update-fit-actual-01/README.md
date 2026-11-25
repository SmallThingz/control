# Hidden-controller USB actual update and floating fit

Compact host-only archive of the completed b4 inactive update, readable floating
fit and owned closure. It follows the separate [preparation archive](../20261125-hidden-controller-usb-update-fit-prep-01/README.md)
committed as `2835625`. That preparation snapshot and the preceding 3c16 actual
archive are unchanged. All ten retained preparation source copies still match
the current RD originals.

| Saved result | Evidence |
| --- | --- |
| Check | `readonly_compatible`; 8/8 checks true |
| Stage | `staged`; 8/8 checks true |
| Install | `replacement_verified`; 7/7 checks true; install terminal 0 and `Success` |
| Fresh fit | task 37353, activity 54419813, window d5c7645 |
| Settings click 01 / lower scroll 01 / Back 01 / close 01 | all saved action terminals exit 0 |
| Closure | `owned_task_closed_and_samples_restored`; exact original Reverb restored |

[Update projections](evidence/update.json) bind predecessor
`3c16ae6ce82fdf32f9edabd7109ec595a19b82168e43e563530c1dae3ca2baaa`
to candidate `1037856f948024f5040f8ac4d6b29741d91a9a0f9b23a49bfbf747bd7a55d2c8`
(34,552,153 bytes), source `b4d1fae436b01b18ee74a29929b34837977dbbaa`,
library `d3aced695a49d193f32edfb9abb21236c5147bfc`. QA UID 11519,
observer06/UID 11522, production samples, caller, IME, device identity and
external-activity hash are preserved in the scoped comparisons. Saved root
admissions record inactive app/observer and no conflicting input, recording or
instrumentation. Root also reported check/stage/install wrapper terminal 0;
that wrapper-exit statement is attributed to the task handoff, separately from
the saved command terminals and final receipts.

[Fit and closure projections](evidence/fit-and-closure.json) retain 1000x1600
content at 421 dpi, rotation 0, display 0, bounds `[40,300,1040,1900]`.
All retained scoped comparisons pass. Back returned Home, then close restored
Reverb task 37175, activity 49513882, window 94c2496, with target, observer,
focus, IME, external-activity hash, device identity and production samples equal.

The new [lower wrapper](sources/root-hidden-controller-settings-lower-01.py) is
an exact 1,808-byte copy with SHA-256
`122344736937c82f2d060dfc1a43d3bf2c6e6de010276b0a27ec4bdb3183525b`.
Static inspection verifies a byte-identical continuation prefix, one top-level
swipe between before/after owned guards, and the subsequent view. The archived
wrapper is source evidence; it was not imported, executed or replayed here.

## Root visual report

[The original root-authored fit report](evidence/root-fit-report.json) is copied
byte-for-byte from the explicitly requested
`B/hidden-controller-root-full100-admission-01/fit.json`, SHA-256
`f6ef4a1e1b1e7de30f46a8155c462a77a24d46c9c11aceb96d9a2a08428a1758`.
It is the sole file read from that admission directory. No full100 campaign
evidence, result or performance acceptance is included.

**Root individually viewed Home, Settings, lower fields and returned Home.**
Root reports readable controls, separated Provider labels, empty Tunnel ID and
Runtime key placeholders, Request notifications OFF, Built-in browser selected,
and no Start/credential/Apply input. The report records the historical normal
notification Allow choice retained on the same UID and current Settings checked;
the user handoff also described notifications as checked. All four image hashes
and byte counts match the saved captures. This archive lane did not view images
or inspect UI; these visual observations remain explicitly root-attributed.

Original flags are preserved without reconciliation or relabeling. The machine
owned receipt retains `onboarding_complete=false`, `ui_test_pass_claimed=false`
and `unobscured_fit_verified=false`; closure retains `visual_fit_claimed=false`.
The separately authored root report retains `onboarding_complete=true` and
`performance_acceptance=false`. [Historical preparation/producer flags](evidence/historical-flags.json)
remain unchanged, and original pre-dispatch unknown records remain historical
unknown records alongside their later saved completion receipts.

## Integrity and limits

[Integrity checks](integrity.json) cover source hashes, eight preparation input
bindings, saved update/admission chains, context pins, scoped comparisons,
terminal results, four image bindings and static lower-wrapper structure.
[source-manifest.json](source-manifest.json) binds 66 selected original files
(7,460,649 bytes) under the named P/B roots; all hashes remained stable on a
second read. [manifest.json](manifest.json) hashes archive payload files and
excludes itself.

Only compact public projections, hashes, the lower-wrapper source and the
explicit root report are copied. No APKs, private preflight, screenshots, raw
device/UI dumps or full100 results are included. Public checks are point samples,
not continuous isolation, kernel process-birth proof, private-data preservation
or migration qualification. No observer runtime, performance or production
acceptance is inferred. This lane made no device/ADB/UI/process-control calls,
reruns, builds, protected-PID inspection/existence/signals or broad process scans,
and imposed no runtime/deadline caps. Original RD sources and the shared RD
checkout were read only. Work remains in the same isolated RAM worktree;
main and other worktrees were not changed or pushed.

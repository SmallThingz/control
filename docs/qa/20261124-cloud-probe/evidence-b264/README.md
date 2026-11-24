# b264 library component evidence

Library `b264272fba049b51ff157d997f3599c96a60fcba` passes **561 JVM tests in
93 suites** and **75 actual CM component tests**. This source repairs native
toolbar action state descriptions; the attached regression
`toolbarNodesExposeCurrentCountAndSiteStateWithoutRevivingRetiredActions` passes.
These are component results, not integrated-app or production acceptance.

## Source and artifact binding

All **923 captured library files** independently match b264. All six tracked
private-display harness inputs match Control
`4eb949cbccfe52023bc91bc6baf18a36d39fe23d`. The build receipt reports unchanged
library/harness inputs and exit 0; the log records **2m 54s**, 55 tasks. The
archived JVM XML independently totals 561 tests, zero failures/errors/skips.

The retained self-targeting `smallthingz.ui.cloudqa` APK is **15,923,845 bytes**,
SHA-256 `7d70eb26e5f48a341e7df77dd558a77e7ad93fe0de93d3b9bdd64b5767e141a9`.
Its local bytes independently match the identity receipt. The saved signature
verification passes v2 signing with QA certificate
`52e99e059ac6720c9e09ff33766dca5eb90d97cead0ffa3566c60f18c7d01654`.
The coordinator's install receipt records the transfer checksum check,
successful installation and UID **10713**. This archive contains no APK copy.

## Completed CM selections

| Selection | Passed tests | Sequenced phases | Display |
| --- | ---: | ---: | --- |
| Browser chrome | 10 | 53 | 277 |
| Main/settings and retention | 5 | 33 | 278 |
| Credential/selector wrappers | 19 | 93 | 279 |
| Detached application widgets | 2 | 2 | None |
| Permission/help/transfer information | 4 | 23 | 280 |
| Command transcript | 9 | 48 | 281 |
| Browser panels | 5 | 28 | 282 |
| Rich app choices | 8 | 48 | 283 |
| Sensitive modals | 10 | 93 | 284 |
| Permission focus | 3 | 23 | 285 |

All ten transcripts end with successful JUnit and command results. Independent
parsing confirms all **444 ordered phases**, all 75 completed test methods and
owned cleanup for every invocation. Detached widgets create no Activity/display.
The exact method lists, intervals and checks are in `verification.json.gz`.

**Primary isolation remains not established.** Chrome, wrappers, transcript,
panels, choices, modal and permission endpoint samples change. Wrapper metadata
also reports an external primary request. The nine available interval reductions
remain unattributed with incomplete target/history coverage; detached widgets
have point snapshots only. Full raw before/after reductions are retained.
Private-focus, IME-excluded fixtures and local callback/input checks do not
establish keyboard-driven composition. Durations are functional test timings,
not performance benchmarks.

`cleanup.txt.gz` records uninstall `Success`, `QA_PACKAGE_ABSENCE_VERIFIED`
and `QA_TASK_FILES_REMOVED`. The coordinator reports removal of **11 owned
files**; the receipt has a removal marker, not an individual file inventory.
Every batch separately records its successful owned-display cleanup.

## Separate application build

The `control-app-*` receipts record a completed app build at Control `4eb949c`
with b264: **11m 51s**, 172 tasks, exit 0 and unchanged source. All 434 captured
app inputs independently match that commit. The app's signed audits,
common-observer compatibility and subsequent runtime status belong to the
[integrated candidate archive](../../20261124-control-app/b264-integrated-candidate/README.md).
The library results do not close the historical 52e app offline failure.

## Receipt integrity

[manifest.json](manifest.json) binds 45 compressed receipts to their original
paths, sizes and SHA-256 hashes. Duplicate supplied gzip copies were checked
against their originals and stored once. `verification.json.gz` is a derived
review; coordinator-only cleanup details are explicitly attributed. All raw
evidence remains in `.tmp/qa-b264-evidence`; APKs, keys and credentials were
not copied. No phone command, build or cleanup was performed for archival.

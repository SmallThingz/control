# Corrected shared UI candidate: ad9bb92

Immutable library `ad9bb92d7f57d9d3ceb8d018f4aef5db544169c6` passes 557 JVM
tests in 93 suites and builds its isolated Android test APK. Actual CM execution
passes all **71 assertions** across the ten selections below. These are shared
component fixtures, not full Control application or production acceptance.

APK SHA-256: `25add3cfe5e71b6060a21e552af19c33de4cebe7136b6e6b72458e07c3c92378`
(16,950,882 bytes), package/target `smallthingz.ui.cloudqa`, UID 10708.

| Selection | Private display | Passed / total |
| --- | --- | --- |
| Credential and selector wrappers | 253 | 19 / 19 |
| Shared application widgets | None; detached views | 2 / 2 |
| Permission/help/transfer content | 258 | 4 / 4 |
| Command transcript | 254 | 9 / 9 |
| Main/settings screen | 255 | 4 / 4 |
| Browser panels | 256 | 5 / 5 |
| Browser chrome | 257 | 7 / 7 |
| Rich app choices | 259 | 8 / 8 |
| Sensitive modals | 260 | 10 / 10 |
| Permission focus | 261 | 3 / 3 |

This rerun covers all nine failures retained in the earlier 4dc run, plus new
regressions. Source alpha, transcript ownership, long-address binding and the
attached/focused fixture corrections are exercised on the actual device.

All phase sequences are complete and each invocation reports owned display
release. Every process stream was drained to a closed empty page. The 58 semantic
cases retain identical primary state digests and shown=false; windowed cases
retain overlapping histories with no new show/start requests or QA relations.
The separate no-launch control snapshots also match.

The final modal and permission selections pass their assertions but **do not
establish isolation**: primary display client/window metadata changes during
both intervals. An unrelated QA application's UID is observed, with no relation
to this fixture UID. Later no-launch observation changes again. That does not
prove causation or exogenous attribution; original snapshots and the reducer's
`unattributed` result remain intact. The old `target_change_observed=false`
field is insufficient to describe this client/window change. No primary focus
or keyboard state was repaired to manufacture acceptance. Further UI work was
paused for attribution/coordination. Universal isolation acceptance remains
`not_established`, including the reducer's clock-coverage limits.

The exact QA package was stopped and uninstalled. Its transferred APK, reducer,
and eleven owned baseline snapshots were removed, cleanup exited 0, and the
device lease was released. Complete compressed receipts, per-selection phase
counts and hashes are in [the manifest](evidence-ad9/manifest.json).

Actual minified Control flows, real keyboard/TalkBack, signed release checks,
application performance and update/recovery qualification remain separate gates.

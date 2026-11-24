# Integrated semantic fixtures: 4dc9426

Immutable library `4dc942632f49fceb5b9fedf0a22066c72b792a66` passed 557 JVM
tests in 93 suites and built its isolated Android test APK. The actual CM device
batch ran 54 tests: **45 passed and nine failed**. These are diagnostic results,
not production acceptance.

APK SHA-256:
`ed13260be268eb5391c79d997514bb2bd1ff759174e44ba80710f840dafac636`
(16,946,806 bytes); package/target `smallthingz.ui.cloudqa`, UID 10707.

| Selection | Private display | Passed / total |
| --- | --- | --- |
| Credential and selector wrappers | 246 | 17 / 18 |
| Shared application widgets | None; detached views | 2 / 2 |
| Permission/help/transfer content | 247 | 4 / 4 |
| Command transcript | 248 | 5 / 7 |
| Main/settings screen | 249 | 3 / 4 |
| Browser panels | 250 | 4 / 5 |
| Browser chrome | 251 | 2 / 6 |
| Rich app choices | 252 | 8 / 8 |

The earlier read-only credential accessibility and Reveal-action failures now
pass. Selector and screen surface assertions found a shared color producer that
truncated alpha to 254; correction `80da1ad` preserves source alpha and awaits
device rerun. The browser-panel removal test did not restore focus after its
preceding disabled-row case; `b9f8de2` restores that precondition and strengthens
the expected destination to Beta. It also awaits rerun.

Transcript failures concern full-text direction and action ownership after
rebind. Chrome failures concern focus restoration, long-address truncation,
popup placement and gesture admission. Their original stacks and assertions are
retained while fixes are prepared; no failed test has been counted as passing.

All phase sequences are complete, with no missing sequence numbers. Every batch
reports owned display release. Each baseline and after snapshot was separately
captured and drained. Primary state digests and IME shown=false match; windowed
batches retain overlap in all three histories, no new show/start events and no
QA history relation. Tracker wall times are not treated as uptime. The offline
reducer still reports universal isolation acceptance as `not_established`.

The exact QA package was stopped and uninstalled, and its transferred APK,
reducer and snapshot files were removed. Cleanup exited 0 and the lease was
released. Live Control, personal data, other windows and production services
were preserved. Complete compressed receipts, hashes, intervals and counts are
in `evidence-4dc/manifest.json`.

These tests exercise shared UI fixtures. Normal Control application flows, real
keyboard/TalkBack, final minified artifacts and application performance still
need their separate qualification.

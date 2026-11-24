# Corrected modal and permission fixtures: 7170223

The immutable library revision `7170223` passed all 13 selected Android tests on
CM. It includes the `d76d8af` fixture-readiness correction: wait for settled sheet
expansion and for both sides of permission-window focus handoff. Security
assertions were retained. The earlier e4 failures remain in
[E4_DEVICE_EVIDENCE.md](E4_DEVICE_EVIDENCE.md).

The test APK SHA-256 was
`8b72d247424a710e6dbe0be29cfe9f38ec215c2b299f30683da2ad67c5c8e012`
(15,710,113 bytes). Package and instrumentation target were
`smallthingz.ui.cloudqa`, installed as UID 10706. The maintained isolation runner
applied Activity IME policy before onCreate/window admission; modal and permission
fixtures used their explicit IME-exclusion arguments. Inputs targeted owned
fixture views only.

| Selection | Private display | Uptime interval (ms) | Result |
| --- | --- | --- | --- |
| Sensitive modal | 244 | 383399335–383416694 | 10 passed, 17.354 s |
| Exact permission-focus methods | 245 | 383593517–383600819 | 3 passed, 7.329 s |

Both batches reported owned display release. Each baseline and after snapshot
was captured, persisted and drained separately. All three reduced histories
retained baseline overlap; primary identities and IME shown=false matched at the
endpoints. No new show/hide or start-input entries appeared, and no QA relation
was retained. Tracker records use wall time and were not treated as uptime
events. The reducer continues to report universal isolation acceptance as
`not_established`; these bounded observations support the incremental fixture
checks, not a universal absence-of-side-effects claim.

The exact QA package was force-stopped and uninstalled, and this run's APK,
reducer and snapshot files were removed. Cleanup completed with exit 0, streams
were drained to closed empty pages, the device lease was released and CM remained
connected. Production Control was not updated.

Compressed complete receipts and their byte hashes are in
`evidence-717/manifest.json`. These results do not cover the later credential
accessibility fix, browser chrome, shared system-bar policy, real IME/TalkBack,
normal Control application flows, or application performance.

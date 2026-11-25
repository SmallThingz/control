# Clear feedback belonging to an abandoned Settings draft

On actual903, denying the long fixture and applying again leaves the draft pending,
as required. Normal Undo then returned all three integration switches to OFF and
disabled Apply, but the failed-Apply footer survived. The operator's original
observation is pinned in validation.json; no new device reproduction was requested.

The change is based on main727ad068, including the marker optimization. It clears
the discard warning and the two Settings Apply-failure summaries when editing,
undoing or leaving the draft. It preserves unrelated errors. Configuration-only
changes reset the discard warning without dismissing an unchanged Apply failure.
Provider denial, consent verification, draft persistence and save callbacks are
unchanged. The existing903/c93 APKs and root's trace comparison are unaffected.

PhoneSettingsStatusTest adds seven focused JUnit tests. The host runner compiles
the exact new pure policy and unchanged draft/verification/apply-operation models,
using the existing cached Kotlin/JUnit tools. All seven pass. A variant retaining
the old clear-only-discard behavior fails five tests; a blanket-clear variant
fails four. All three compilations exit0. Original logs and generated variant
sources are retained under run-01; no overall computation timeout is used.

The Activity diff is independently constrained to the reset method and its
configuration-only call. This is host/source validation, not Android Activity,
pixel or provider-ledger runtime qualification. No Gradle, app/native build,
network or device operation ran. The eventual combined build must compile the
Activity and include this test class normally.

The runner uses an exclusive run-01 directory and must not overwrite this retained
run. It is preserved as the executed procedure, not an instruction to rerun an
already accepted suite. Compiled classes and scratch output remain only in the
owned RAM worktree; the Git packet contains source, receipts and small logs.

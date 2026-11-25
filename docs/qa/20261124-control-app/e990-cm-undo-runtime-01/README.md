# CM b13 update and normal Undo regression

**Actual runtime check passed on 2026-11-25.** QA b13/e990 replaced903 with the
same signing key and UID10716. All twelve declared preservation checks passed.
The old owned task8866 was removed once; its immediate finishing sample remained
a failure, then a separate read-only reconciliation established absence and
restoration of the incoming caller. No close was replayed.

New task8867 was opened once. The OEM did not honor the requested launch size;
one normal same-task resize produced the user's preferred wider, shorter window:
1560×1220 logical, 1092×854 physical at scale0.7, display0/rotation0/464dpi.
Home and Settings were actually viewed and readable. This observed tuple is a
starting preference; newer user adjustments and current orientation take precedence.

With the unchanged fixture that had previously received a normal **Deny**,
all three integrations were first observed committed OFF. Only the long fixture
was toggled ON. Normal Apply produced the same pending-changes footer. Normal
Undo then cleared that footer, returned all three switches to OFF and disabled
Apply. The final hierarchy hash exactly equals the clean pre-toggle hierarchy.
The final screenshot was viewed. No fixture reset, regrant, credential or direct
service start was used. The previous903 stale-footer failure remains in the
[original archive](../bd555-cm-local-integration-01/README.md).

[Outcome](outcome.json) records exact identities, UI artifacts and limits.
[Terminal results](terminal-results.json) retain original holds and the later
observed outcomes, including closed empty EOFs. [Source bindings](source-bindings.json)
identify the one-shot helpers and exact submitted code. Raw screenshots, XML,
private state and native request keys/proofs remain private. The helpers are
historical execution evidence, not instructions to replay these operations.

No host suite or Android test suite was repeated. Existing updater controls were
retained; the narrow caller selector was checked against its actual retained
metadata. Archive validation checks JSON, source syntax and file hashes only.

This closes the specific stale-footer runtime regression. It does **not** qualify
active recovery, public-edge connectivity, MCP agent approval or production.
Genuine connector issuance still returns HTTP403. Earlier frame-performance and
direct07 preservation failures remain failed. Production was not updated.

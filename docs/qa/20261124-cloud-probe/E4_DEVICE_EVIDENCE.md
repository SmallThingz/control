# e4c3e51 device qualification: failures retained

Root executed the exact library `e4c3e51` with the maintained `6408bb1` harness.
The isolated APK SHA-256 was
`451fc655a5fa1fdb2ebd293873d1925331b3941a60264210b4c6e6a6604bdd13`.
It targeted only `smallthingz.ui.cloudqa`, installed as UID 10705. All input was
local dispatch to owned fixtures on private displays. This does not establish
real keyboard, TalkBack, full Control application, or physical performance results.

| Selection | Private display | Uptime interval (ms) | Result |
| --- | --- | --- | --- |
| Admission/render probe | 240 | 382260108–382261205 | 1 passed |
| Sensitive modal | 241 | 382342778–382352461 | 3 passed, 7 failed |
| Exact permission-focus methods | 242 | 382507839–382512197 | 2 passed, 1 failed |
| Credential and selector wrappers | 243 | 382707020–382719119 | 14 passed, 3 failed |

The probe verified admission flags before onCreate, before window add and at first
attachment; its 320×720 PixelCopy contained 13,280 expected samples. A local action
changed fixture state. Each batch reported its private display released. The
package, APK, metadata reducer and exact temporary snapshot files were removed;
the cleanup stream completed with exit 0. CM remained connected afterward, and
the cooperative lease was released. The live Control application was not updated.

Each bounded baseline and after snapshot was separately persisted and drained.
All three histories retained baseline overlap. Primary focus/client identities and
the false IME shown state matched at endpoints. No QA relation appeared in the
retained histories, and no show/hide or start-input event was recorded within any
test interval. The probe's wider before/after interval included external-primary
requests outside its test interval; this is not evidence of human causation.
Tracker wall times were not silently converted into uptime. The reducer deliberately
leaves universal isolation acceptance unestablished; chronological tool completion
provides the collection order, not its offline `capture_after_interval_verified`
field. These observations qualify incremental owned-fixture testing, not every
possible OEM event or production keyboard behavior.

Seven modal failures occurred at the common `canRespond` precondition before the
test action. Permission line 218 asserted cover focus after observing only prompt
focus loss. Library `d76d8af` changes test readiness to require settled expansion
and both sides of focus handoff, without weakening security assertions. An isolated
host replay reproduced geometry becoming ready while the sheet was still hidden
and animating. The original device receipt lacks that state snapshot, so the exact
cause of each modal failure remains to be confirmed by the corrected device run.

Wrapper failures remain open:

- Read-only credential accessibility reports an editable node (line 119).
- Reveal touch-margin routing fails its geometry precondition (line 523).
- Selector traversal fixture has no sampled title pixels (line 454), before the
  unchanged-bind and selection-only performance assertions.

Complete local receipts, including original failures, are under
`.tmp/qa-e4-evidence/`: `probe.txt`, `modal-tests.txt`, `permission-tests.txt`,
`wrappers-tests.txt`, paired reduced JSON snapshots, and `cleanup.txt`. No failure
was rerun blindly or counted as passing. Updated candidates require their own
immutable build and device evidence.

# Manual landscape first layout and targeted cleanup

The coordinator reports one successful normal, non-instrumented QA launch whose
Home fitted fully and readably, followed by exact cleanup of task **8805**.
No input or resize was sent. This manual result is separate from the
[failed physical IME attempt](../physical-floating-v6-ime-attempt2/README.md),
which used the same app but failed before its visibility/editor phases.

## Exact target and coordinate spaces

[The QA-only receipt](manual-landscape-receipts.json) binds app **`9beca481…`**,
UID **10709**, task **8805**, ActivityRecord **49207515**, window **efd4013**,
PID **31581**, root/shell launch provenance and intent flags **`0x18000000`**.
The sole new task is freeform, with one Activity; its requested and reported
logical bounds are **[1020,80]–[2240,1910]**.

| Evidence | Coordinates or dimensions |
| --- | --- |
| Logical app content | **1220 × 1830 px**, **421 × 631 dp**, density **464**, rotation **3** |
| Landscape screen rectangle | **[1020,80]–[1716,1124]**, **696 × 1044 px** |
| InputDispatcher frame, natural portrait coordinates | **[80,996]–[1124,1692]** |
| Physical/logical size ratio | approximately **0.57** on both axes |
| Separately reported InputDispatcher `globalScale` | **1** |

The raw InputDispatcher frame is **not** a landscape screen rectangle. With the
reported landscape display width 2712 and rotation 270°, the mapping
`[2712-bottom, left, 2712-top, right]` reproduces the coordinator's landscape
rectangle. The approximately 0.57 size ratio is not the `globalScale=1` field.
The archive verifies these metadata relationships; the readability observation
is attributed to the coordinator, who inspected the phone image.

The screenshot remains **phone-only** because it includes other user UI. Only
its recorded metadata is retained: **1,879,387 bytes**, SHA-256
`320bd0eb3cd5f11275eed12ccb99b8db7a07c5b87b8fc5eeb5be1717536ac101`.
Archive work did not retrieve, inspect or independently rehash the image.

## Launch, existing task and cleanup

[The exact public collector](qualify-landscape-launch.py.txt), **4,160 bytes**,
SHA-256 `8aa68a5ebc3a818dd05861022b1ce5181f9c5a71e57e7652c7edf2ced1223a8a`,
is preserved as inert text. It binds the helper JAR hash
`3a9b37d638a264ad6885de085af092ab3d44b8a0e8ed72ad1729aa64224a98a7`
and makes one `ControlFloatingLaunch launch` invocation through
`/system/bin/app_process`, with exact bounds and a correlation nonce. The launch
receipt reports exit 0, start result 0, display 0 and windowing mode 5. The nonce
matches the invocation. No collector was executed during archive work.

Preflight records no current recording state and no shown IME. Foreground text
is reduced to a hash in the committed projection. Pre-existing QA task **8804**
was present in the before inventory and excluded from new-task selection.
It was not the target of the recorded cleanup. The coordinator later found it
gone before the first IME attempt's stale-inventory preflight; no cause is
assigned to that disappearance.

The cleanup receipt records **`am stack remove 8805`**, exit **0**, empty
stdout/stderr, `target_absent=true` and equal foreground-focus fingerprints
before/after. The coordinator identifies that unchanged foreground as Brave.
The supplied launch collector does not contain the later cleanup guard source;
the outcome and exact target are verified from the cleanup receipt, without
claiming an independent review of that guard's implementation. This does not
prove process death or continuous focus isolation.

## Projection and integrity

The complete local source JSON is **18,320 bytes**, SHA-256
`1186f5ec7c727281fc6749c90e07cc3c16cd6554a5b49e0d8d45905e63e1c45b`,
at `.tmp/floating-api-review/landscape-first-layout-receipts.json`.
This is the actual saved JSON representation; transport/wire byte counts are
not used as its file size.

The committed receipt is explicitly **derived**. It retains the unique target
QA task head, ActivityRecord, provenance, Intent, parsed configuration, parsed
QA-owned input row, launch and cleanup results. Raw AM blocks, the old task's
block, unrelated app sections, full input/window dumps, pointer tokens, locale
details, focus text and image bytes are omitted. Source/block/row fingerprints
bind the omitted originals; no absence claim follows from this minimization.

[verification.json](verification.json) records identity, geometry, nonce and
cleanup checks. [manifest.json](manifest.json) distinguishes the derived receipt
from the byte-exact collector, and hashes the authored records; it excludes
itself. No binary artifact is duplicated. The source snapshot has pre-launch
metadata only, so this packet makes no before/after preference-preservation
claim. No provider credential, active service, keyboard-origin input, performance,
active recovery or new-feature device acceptance is established by this manual
first-layout result.

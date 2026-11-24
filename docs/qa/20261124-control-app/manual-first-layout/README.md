# Manual portrait first layout and targeted cleanup

Root's **single normal-QA launch succeeded**, start result 0, on app
`9beca4817e478905cc541a1e2905eee2cf16d45b8aff810d25f121223067b499`.
The first retained post-launch metadata shows the requested freeform layout;
root visually reported readable, correctly fitted content without clipping.
This was **not an instrumented test**. Subsequent targeted cleanup reports task
8799 absent. Neither result establishes performance or active recovery.

## Exact first-layout evidence

[manual-first-layout-receipts.json](manual-first-layout-receipts.json) is a
**derived QA-only projection**, not the original capture. It retains QA identity,
the empty QA-task inventory, preflight booleans/focus hash, exact helper argv and
JAR hash, launch result, target QA task head, ActivityRecord, provenance and
Intent, structured configuration, screenshot hash/size and structured QA input
layout. No full AM block, unrelated app sections or raw window/input dump is
committed. The first-launch request was
`[0,250,1220,2202]`, display 0, freeform mode 5, `NEW_TASK|MULTIPLE_TASK`
(`0x18000000`), with an ownership nonce and root/shell provenance.

| First observation | Value |
| --- | --- |
| QA task / UID | 8799 / 10709 |
| ActivityRecord / PID / window | `259119917` / 22087 / `5584fc4` |
| Logical content | 1220 × 1952 px; reported 421 × 673 dp |
| Density / rotation | 464 dpi / 0 |
| InputDispatcher physical frame | `[0,250]–[854,1616]`, or 854 × 1366 px |
| Physical/logical size ratio | Width 0.7; height approximately 0.6998 |

The approximate 0.7 ratio is distinct from the retained InputDispatcher
`globalScale=1` field. It is not a reusable coordinate transform. The task block
reports one Activity, resumed/visible/drawn, with the expected launch flags.
These are first **observed post-launch** records, not proof about every earlier
system starting surface. No resize, correction or input preceded this capture.

The original local capture remains unchanged at
`.tmp/floating-api-review/manual-first-layout-receipts.json`: **10,569 bytes**,
SHA-256 `1e2ed5d79c189bec14102b678d0d6d0c35a16c858230a6f04b39d62782482263`.
The projection also binds the original target-block and input-row hashes.
Unselected AM lines, other-app identity/focus metadata and raw input-row details
are omitted; their omission does not imply runtime absence.

The screenshot's **recorded** SHA-256 is
`6f3b591a1ad68c711226c69c6a057e1442508138308816a57af4085290c3091e`,
size **2,185,192 bytes**. The original remains phone-local at the owned
`floating-explicit-bounds-v1/first-window.png` location. **No PNG is copied into
Git** because it includes unrelated user UI. Archive work neither read nor
independently rehashed the image; readability is root's visual observation.
The separate first-frame JS output is not included as a file in this bundle.

## Helper and collector provenance

[qualify-launch.py.txt](qualify-launch.py.txt) preserves the exact executed
launch collector as historical source; it was not rerun for this archive.
The helper is already committed at `832cdc5d6417e4581d8f4820c589aa1f5f8821ff`:
[Java source](../../../../scripts/qa/ControlFloatingLaunch.java) and
[operator documentation](../../../../scripts/qa/ControlFloatingLaunch.md).
The temporary and committed Java bytes match SHA-256
`c1efaef052212668de4ddba8e752a08dc978a0b22e40f554545fb492a9b14ef6`.
The retained 4,368-byte JAR matches the invocation's SHA-256
`3a9b37d638a264ad6885de085af092ab3d44b8a0e8ed72ad1729aa64224a98a7`.
The JAR stays local; no rebuild or deterministic-build claim is made.

## Later state and cleanup: preserve both attempts

Root subsequently reported successful Settings-gear and Cloudflare-choice
actions, followed by minimization/focus change. The attempted guarded scroll
aborted before input. No credential was entered, provider configuration saved
or QA service started. Later mini/hidden-task states do not rewrite the first
layout; no root fullscreen launch or corrective resize is reported.

The first cleanup collector **failed before removal**. Its exact
[failure traceback](cleanup-collector-failure.txt) remains preserved. Coordinator
reconciliation found duplicate Task blocks: choosing `max(owned,key=len)` had
selected a secondary hierarchy block without the Intent. This is a collector
selection failure, not evidence that the app task's identity changed.

[cleanup-corrected.py.txt](cleanup-corrected.py.txt) preserves the corrected
source. It selects exactly one block with the original `Hist #0` ActivityRecord,
QA UID/package, root/shell provenance, launch flags and sole-Activity check,
then checks that QA is not focused and has no active service before removal.
[manual-cleanup.json](manual-cleanup.json) is likewise derived: it records
`am stack remove 8799`, exit 0, empty stdout/stderr, `target_absent=true`, and
identical before/after focus hashes. Original focus text is not committed.
The **520-byte** original local cleanup capture is bound by SHA-256
`7c9aba81ca1c3932d39e8653c6d7ef173e51c65730ac1a87b3e67bf4ed0345fb`.
This is a targeted task-removal receipt, not an app-process-exit
or continuous-focus proof. Full before/after cleanup dumps are not included.

## Integrity and limits

[verification.json](verification.json) records independent consistency and
source/JAR checks. [manifest.json](manifest.json) distinguishes the two derived
receipts from the three unchanged public collector/failure source files. Each
retains its original source hash; authored README/verification files are also
hashed, excluding the manifest itself. The metadata snapshot precedes the manual
flow; no post-flow saved-data comparison is manufactured from it. Later interaction
and collector-diagnosis details are coordinator-reported where raw records are absent.

This qualifies the observed **manual portrait first-layout route and targeted
cleanup** only. It does not qualify landscape, a physical-v6 instrumented launch,
actual keyboard credential entry, saved provider configuration, service recovery,
paired performance or production readiness. Archive work performed no phone
action, build, image transfer, source change or replay of either collector.

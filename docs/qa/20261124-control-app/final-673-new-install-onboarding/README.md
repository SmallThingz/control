# New QA installation: blocking fresh-onboarding visual failure

**Fresh onboarding is blocked and incomplete.** Root visually reviewed the
first and settled phone-only images and reports an oversized **Continue pill
only**, rather than a usable onboarding layout. This is an actual blocking UI
observation on frozen final439, not a passed normal flow. Source-level cause is
under investigation. The archivist has neither viewed nor exported the images.

The new installation and launch are distinct from the prior UID **10709**
post-onboarding update/fit/private-flow evidence. **No prior pass or migration
continuity transfers to the new UID 10716.** Earlier post-onboarding checks did
not exercise this fresh-data case.

## Absence and new installation

[Package absence](package-absence.txt) retains exact argv/results: the filtered
package list returns only QA test package UID **10710**; exact QA `pm path`
returns exit **1**, empty output. [Package/data absence](package-data-absence.txt)
also records no exact QA package in the retained-package query, package dump
"Unable to find package", and absent QA data directory. These observations do
not identify the removal actor/cause. Root's last-known-present time is **18:00
UTC**, reported separately.

[Install result](final-673-clean-install-v1/install.json) is exit **0**,
`Success`, empty stderr; exact installer argv is not supplied.
[After](final-673-clean-install-v1/after.json), sampled **18:19:18.134 UTC**,
and [summary](final-673-clean-install-v1/summary.json) bind:

- APK `43960d5946cdb8fbf075b6f62ca3d0ebb3fa34d2e2a61f1dce95595416243628`;
  package `app.smallthingz.control.uiqa.cloud`, version **36**, new UID **10716**.
- Empty sampled QA file inventory, no QA process and absent QA service.
- Production identity/process and listener samples equal to
  [before](final-673-clean-install-v1/before.json). These comparisons reproduce
  from supplied originals; public projections retain canonical fingerprints.

This is a new install after observed absence, not an update/data-preservation
result or active transport recovery.

## Separate prelaunch failures

The [v8 IME attempt](../final-673-ime-v8-attempt1/README.md) failed at
`q.snapshot` / `package_uid_unresolved`, before install/launch/input.
The retrieved [952-byte transcript](ime-v8-attempt1-preflight-failure.txt) has
SHA-256 `069fe12a85cc25f84486bcb571265d0b9e9aa8e1681f6d736857d7ee397e559b`.
The separately preserved **953-byte** original is exactly these bytes plus one
terminal newline. Both representations remain unchanged.

The subsequent [floating-v1 guard error](new-float-attempt1-rotation-guard.txt)
reports `AssertionError: Rotation changed` at the guard immediately preceding
the launch call. Its [preflight](final-673-new-install-floating-v1/preflight.json)
and [planned invocation](final-673-new-install-floating-v1/invocation.json)
were rotation **1**, logical **1220 × 1830**; its successful
[probe](final-673-new-install-floating-v1/probe.json) reports `launched:false`.
No v1 launch result exists in the supplied packet. This is an operator admission
failure, not the fresh-onboarding UI failure and not an executed IME test.

## Actual portrait launch and visual failure

The separate v2 [invocation](final-673-new-install-floating-v2/invocation.json),
[probe](final-673-new-install-floating-v2/probe.json) and
[launch](final-673-new-install-floating-v2/launch.json) share the exact nonce.
Launch returns exit **0**, start result **0**, display **0**, mode **5**.
The [QA task projection](final-673-new-install-floating-v2/new-task.json) and
[terminal result projection](new-float-attempt2-result.json) bind:

| Observation | Value |
| --- | --- |
| Task / UID / PID | **8818 / 10716 / 25334** |
| ActivityRecord / window | **75053386 / 54fe5c0** |
| Provenance / flags | root UID 0, `com.android.shell`; `0x18000000` |
| Initial logical bounds | **[0,250]–[1220,2202]**, **1220 × 1952 px** |
| Content / density / rotation | **421 × 673 dp / 464 dpi / 0** |
| Task state | freeform, resumed, visible, not finishing |
| Helper SHA-256 | `3a9b37d638a264ad6885de085af092ab3d44b8a0e8ed72ad1729aa64224a98a7` |

Root's first visual review reports the oversized Continue-only layout; the
settled image confirms the same blocking UI problem. A successful start and
matching initial logical bounds do not establish pixel/layout correctness.

| Phone-only image receipt | Bytes | SHA-256 |
| --- | ---: | --- |
| [First observed](final-673-new-install-floating-v2/first-window.png.receipt.json) | 1,903,672 | `d4afb5742013c5eadcafa02bf54a2b671540e3fe796b0bc008079295e69d3796` |
| [Settled](final-673-new-install-floating-v2/settled-window.png.receipt.json) | 1,806,455 | `fcb49807f270154bbbf98e2ba6d077b7f5f962f1fe33264c8074a16bc13e3c47` |

Images include unrelated user content and remain phone-only. Visual findings
are attributed to root; hashes bind supplied image receipts, not an independent
image rehash or compositor first-frame proof.

## Later geometry observation and operator errors

The [first settled-reader error](settled-reader-attempt1-error.txt) preserves
`IndexError: list index out of range` at `a[2]`. It is a metadata-reader error,
not an app crash. The corrected read's
[QA-only projection](settled-reader-attempt2-result.json) identifies the **same**
task **8818**, ActivityRecord **75053386**, PID **25334**, UID **10716** and window
**54fe5c0**, now with InputDispatcher frame **[130,423]–[570,1127]**
(**440 × 704 px**), `globalScale=1`. This later frame is not the initial logical
bounds; it is not evidence of a successful initial fit. Root reports an external
window adjustment. **No actor or causal connection to the visual failure is
inferred.** Source cause remains pending investigation.

Root reports that the sole cleanup request was **rejected before execution**
with `INVALID_ARGUMENT` because cwd lacked its leading slash.
**No removal occurred.** No raw rejection transcript or successful cleanup
receipt is supplied; [operator observations](operator-observations.json) retains
this attribution. The externally adjusted task is preserved, not closed.
Root reports **no owned UI input after launch, no Continue click, no notification
prompt interaction, and no provider grants/calls**. Normal onboarding remains
incomplete. No IME, performance, active endpoint/recovery or readiness pass follows.

## Retention and verification

[Verification](verification.json) fingerprints all **18 supplied phone JSON
records and seven terminal transcripts**, reproduces install/sample/nonce/task
comparisons, and distinguishes exact originals from minimized public projections.
The **16,111-byte** retrieval envelope hash
`706f0c0c8e6d23ef3e76c0900c854a8dfc27e29b0ec3b4857e078dd317dd31a9`
is the coordinator's verified transfer report; that envelope itself is not in
the supplied directory and is not claimed rehashed by the archivist.

[Manifest](manifest.json) binds original and stored bytes. Non-QA sample rows,
unrelated foreground identifiers, locale/configuration blocks and binder tokens
are omitted or fingerprinted. No screenshot, credential or raw unrelated UI is
committed. Original local records remain under
`/workspace/control/.tmp/control-final-673/new-install-evidence`; none were
rewritten or deleted. No phone/build/test execution occurred during this archive.

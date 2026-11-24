# Provider fixture installation, blocked preflight and portrait fit

The supplied receipts record successful background installation of the synthetic
provider fixture, an initial visible-launch attempt blocked by active recording,
then one successful portrait launch and targeted removal of fixture task **8809**.
This is manual fixture-window qualification. **No provider grants or calls were
performed**, as reported by the coordinator; provider consent, the new Control
feature flow, performance and active recovery are not qualified here.

[receipts.json](receipts.json) is a **derived QA/fixture-only projection**, not
the complete original capture. [verification.json](verification.json) records
the comparisons independently reproduced from that capture. No phone commands,
builds, collector executions or screenshot reads occurred during archiving.

## Installation and preserved QA state

The installer returned exit **0**, `Success`, and empty stderr. Its summary
records installed fixture APK SHA-256
`8bbda04b1b4ac1e9616e6ddd11bb43eb6b4839a881abba88bc27374a69126cbc`.
The later launch identifies package **`app.smallthingz.control.qa.mcpprovider`**,
UID **10714**. The installed-hash assertion is retained from the collector;
the archive does not independently query the phone or rehash that APK. The
exact installer argv/source was not supplied in this envelope.

Control remains QA APK
`9beca4817e478905cc541a1e2905eee2cf16d45b8aff810d25f121223067b499`,
package `app.smallthingz.control.uiqa.cloud`, UID **10709**, version **36**.
Before/after installation samples are **2,397 ms** apart. QA identity, all five
preference-file hashes/sizes/owners and QA service state match; no QA process or
service is present at those endpoints. Production and listener point samples
also compare equal. Their raw identities/process/listener rows are omitted;
canonical fingerprints and equality results preserve the comparison.

## Initial visible attempt: blocked before probe or launch

[preflight-failure.txt](preflight-failure.txt) retains the exact **328-byte**
traceback, SHA-256
`231c5fcc8d470897e54a7a41903fd98b4df7b2b79b7dfc3d38314ca090daa5ba`.
It reports `AssertionError: Active recording state` at guard line **28**, called
from line **39**. Those lines match the retained local landscape collector.
Source review confirms this guard precedes both helper probe and launch. Only
the before snapshot and empty fixture-task inventory exist for that attempt in
the supplied envelope. Output-directory creation and metadata reads occurred
before the guard; fixture installation was an earlier, separate operation.

This is a **blocked preflight**, not an executed app/JUnit failure or a successful
landscape fit. No numeric outer exit receipt is supplied. No task cleanup was
needed for this blocked launch. The later portrait launch is a separate attempt.

## Successful portrait launch and exact flags

The helper probe returned exit 0 and `launched=false`. The subsequent single
launch returned exit **0**, start result **0**. Its correlation nonce matches
the invocation, with helper JAR hash
`7f46fd6b0ab466acbc49b640c4c13291028d9e78337305e6eb0a986bc0f096e6`.
The recorded argv is `/system/bin/app_process /system/bin FixtureFloatingLaunch
launch <owned-nonce> 0 250 1220 2202`; the exact public nonce is retained in the
derived receipt. Display **0** and freeform mode **5** were requested. The task
metadata independently reports freeform mode.

| Target observation | Value |
| --- | --- |
| Task / fixture UID | **8809 / 10714** |
| ActivityRecord / PID | **144753905 / 12847** |
| Activity | `app.smallthingz.control.qa.mcpprovider/.FixtureActivity` |
| Launch provenance | UID 0, `com.android.shell`, user 0 |
| Logical bounds | **[0,250]–[1220,2202]**, or **1220 × 1952 px** |
| Reported content / density / rotation | **421 × 673 dp / 464 dpi / 0** |
| State | One Activity, resumed, visible, not finishing |
| Actual Intent flags | **`0x18800000`** |

`0x18800000 = 0x10000000 | 0x08000000 | 0x00800000`: **NEW_TASK,
MULTIPLE_TASK and EXCLUDE_FROM_RECENTS** are all present. The helper source sets
the first two; the fixture manifest has `android:excludeFromRecents="true"`.
Both reviewed files match commit `1d7e829`. The original collector's
`has_expected_launch_flags=false` is preserved: it checked the exact string
`flg=0x18000000`. That false marker does **not** mean MULTIPLE_TASK was missing.
This source comparison is not an independent reconstruction of the signed APK.

The coordinator visually reported a readable, scrollable fixture at approximately
**0.7 scale**, physical **854 × 1366 px**, without input, resize or correction.
Screenshot SHA-256
`68716e2d4ef60d0686f2d257ea89b5cb2ede1e94bcbd279d67c0d5084a4882e6`
is recorded in root status `bbdb8c5` and the coordinator's report. The image
remains **phone-only** because it includes other user UI. This archive neither
views nor rehashes it; physical scale/readability is attributed to that review,
not inferred from the logical task bounds or claimed as a first-frame guarantee.

## Cleanup: preserve the initial collector failure

The coordinator reports that an initial cleanup parser rejected duplicate task
hierarchy entries **before removal**. A corrected unique `Hist #0` selection
then removed the exact owned task. This first parser failure is not evidence
that the task's identity changed. Its raw failure and corrected cleanup source
are not included in the supplied envelope, so no independent guard-source
review is claimed here.

The supplied final cleanup receipt records exit **0**, empty stdout/stderr and
`target_absent=true` for **8809**. Foreground fingerprints before/after cleanup
match. QA identity, five preference files, absent QA process/service endpoints,
production samples and listener samples match across the portrait attempt;
the before/after snapshots are **173,193 ms** apart. These are point comparisons,
not proof of uninterrupted isolation, fixture process death or continuous focus.
The supplied cleanup receipt does not contain its exact command argv.

## Retention and minimization

The complete local JSON remains at
`.tmp/floating-api-review/fixture-install-and-fit-receipts.json`: **27,071 bytes**,
SHA-256 `51724c6919610a43f05f22139f10cb91ca695d16fb343a4551d09525948e02c2`.
The projection retains only QA/fixture identity and metadata, a unique fixture
task head/history record, provenance/Intent, parsed configuration, launch and
cleanup results. Broad before/after rows, raw task blocks, locale, other-app
focus text, window/input dumps and images are omitted. Original hashes bind
omitted material; omission does not imply runtime absence.

The reviewed historical collectors remain local, unexecuted during archiving:

- `qualify-fixture-landscape-launch.py`: **4,840 bytes**,
  SHA-256 `e27096e46dbbb6736d2390aae1159a7b0e73fc2e0bb3f683b0b6f5f91a8373f2`.
- `qualify-fixture-portrait-launch.py`: **4,833 bytes**,
  SHA-256 `20aeee113ff7aec1a41f9b7ba132ac37e97057c2a05c67113def1bf3c2e476f1`.

[manifest.json](manifest.json) distinguishes derived receipts, the byte-exact
preflight stderr and authored documentation. No screenshot, APK, token,
credential, raw other-app metadata or full system dump is committed.

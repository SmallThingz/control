# Private v6: both existing-history flows pass

Both actual private-display runs pass on unchanged discovery QA app
**`9beca481…`** with signed observer **`2deb9da6…`**. Each reports **OK (1 test)**,
all **six recorded checks true**, one owned Activity and its runner's display
release receipt. These are the two explicit
[existing-history selections](../EXISTING_HISTORY_FIXTURES.md), with exactly one
known public example.com visit retained before each invocation.

| Selection | JUnit time | Ordered phases | Runner display released | Phone JSON objects |
| --- | ---: | ---: | ---: | ---: |
| `offline-existing-history` | 3.420 s | 16 | 293 | 8 |
| `network-existing-history` | 3.178 s | 15 | 294 | 7 |

The earlier [empty-history fixture failure](../private-v5-offline-attempt1/README.md)
remains failed; its original empty-history test is unchanged. The
[private-v4 admission failure](../discovery-normal-resume-attempt1/README.md)
remains unresolved. Neither pass establishes a production app bugfix, physical
floating-window geometry, continuous primary isolation, performance, active
service recovery or production readiness. New description/mode/MCP feature work
is outside this tested app and has no qualification from these runs.

## Build, app and test identities

Actual observer build source is
**`1399105326cdb54f60a26891a4b187a21f2aff21`**. All **539 captured inputs** in
[source-before.json.gz](source-before.json.gz) independently match that commit.
[build-result.json](build-result.json) records exit 0 and unchanged source,
finishing **2026-11-24 16:08:28 UTC**;
[build.log.gz](build.log.gz) records **BUILD SUCCESSFUL in 47s**. Both device
command records use this same test-source revision; no provenance correction
is needed for these two invocations.

[artifact-identity.json](artifact-identity.json) binds signed observer
**`2deb9da6136ed4979f1c9a80122745570419eb20074bcfc1852e0e7cbe45c8b0`**,
**828,193 bytes**. The retained signed APK was independently rehashed and its
signature reverified during archive work. The raw build-APK hash `38dee752…`
is recorded, but that raw APK was not independently rehashed.
[signer-verification.txt](signer-verification.txt) records the v3 signer,
certificate **`52e99e059ac6720c9e09ff33766dca5eb90d97cead0ffa3566c60f18c7d01654`**.

The app is **`9beca4817e478905cc541a1e2905eee2cf16d45b8aff810d25f121223067b499`**,
package `app.smallthingz.control.uiqa.cloud`, UID **10709**, version **36**,
app build source `0948e62a0f6edccc3f3e08d0c52c616c10986b26`, library
`b264272fba049b51ff157d997f3599c96a60fcba`. This observer build does not rebuild
or change that installed app. The source change adds separate fixture selections
and their strict UI assertions; it does not reset history or change production
behavior to accommodate the old failed test.

## Exact invocations and raw evidence

The envelopes preserve the exact argv, fixture binding, before/after snapshots,
primary fingerprints and original summary, without changing their bytes:

- [Offline receipts](device-offline-existing-history-receipts.json),
  [summary](device-offline-existing-history-summary.json) and
  [raw stdout, gzip](device-offline-existing-history-stdout.txt.gz).
- [Network receipts](device-network-existing-history-receipts.json),
  [summary](device-network-existing-history-summary.json) and
  [raw stdout, gzip](device-network-existing-history-stdout.txt.gz).

| Raw output | Decoded bytes | SHA-256 |
| --- | ---: | --- |
| Offline | 25,204 | `f1223b95ce053232945052115a01355b829af1ceeaeebad5c23c2900dac5aae8` |
| Network | 23,850 | `e5cd657aa7940c592e35328f9dfd91c108b5d568be53067f859a6df310c2b8f8` |

Both use `/system/bin/am instrument -w -r --user 0`, the exact eight arguments
in their command record, contract `control-normal-app-v1`,
`disableAnalytics=true`, and runner
`app.smallthingz.control.uiqa.cloud.test/dev.aicore.app.phone.qa.ControlPrivateDisplayRunner`.
Each invocation selects exactly one whole class:

| Mode | Class in `dev.aicore.app.phone.qa` | Passing method |
| --- | --- | --- |
| `offline-existing-history` | `ControlOfflineExistingHistoryFlowTest` | `providerDraftsRequestsIntegrationsAndBrowserTabsPreserveExistingHistory` |
| `network-existing-history` | `ControlBrowserNetworkExistingHistoryFlowTest` | `httpsCompletionHistoryAndTabRestorationWithExistingVisit` |

The offline envelope additionally records this successful test-APK installation:

```text
/system/bin/pm install -r --user 0 /data/local/tmp/control-qa-active-recovery-20261124/control-private-existing-history-v6-test.apk
```

Network uses the already installed observer; its collector verifies that
installed APK's hash before instrumentation and has no second install receipt.
The exact supplied public collector sources are archived as inert text:
[offline](run-offline-existing-history-v6.py.txt), SHA-256
`968e88c58008d413b72d3c9a765fc94d6cc3368a70c9e525012f625e6e3f24cc`,
and [network](run-network-existing-history-v6.py.txt), SHA-256
`da730ece901b702bf61739d19597cd1859a6c41b50db9d29543800aaa4abb41d`.
They were not executed during archive work. Their `qa_recovery.py` dependency
hash in [verification.json](verification.json) was measured locally after the
runs; it is not a pre-run attestation of device-executed bytes.

Independent parsing reproduces both six-check summaries, the one successful
JUnit method per class, each sequential phase list and batch-completed phase,
`owned_display_released=true`, and terminal `INSTRUMENTATION_CODE: -1`.
JUnit success and batch completion are checked separately from the wrapper's
exit 0. No external post-run AM/WM display/task snapshot is supplied in this
bundle; cleanup evidence here is the runner's release receipt.

## Coverage, retained data and limits

Offline checks the existing visit before provider drafts and Undo, request
dependency and Undo, integration opt-out, rejected HTTP navigation, tab
close/restore and return to Home. It does not open the visit or request a page.
All five captured QA preference-file hashes and sizes are identical before/after.

Network checks real public `https://example.com/` completion/TLS/title/address,
same-document history, app Back, renderer Forward, tab restoration and removal.
**Renderer Forward is not the app's Forward popup action.** This does not cover
History/Clear history menus, redirects or general cross-document navigation.
Four of five captured preference files are unchanged. Only
`WebViewChromiumPrefs.xml` changes, **298 to 361 bytes**, with exact hashes in
[verification.json](verification.json); its private contents were not read or
archived and the change's contents/cause are not inferred. In this run the
`phone_browser.xml` history hash remains **`0b2c7949…`**, although the source
contract permits normal public-title updates rather than promising identical
network-test preferences.

Both fixture receipts bind count **1**, `known_example_url=true`, and that same
browser preference hash before invocation. They retain no title, credential or
arbitrary browsing contents. Source review confirms no storage seeding, history
deletion or empty/nonempty fallback in these selections.

Primary focus/IME fingerprints match before/after, with `input_shown=false`.
QA package identity, production APK/process identity and the production
8765/8766 listener samples also match. Sampling intervals are **5.305 seconds**
offline and **5.497 seconds** network. Both QA process samples are empty and
QA service is absent at both endpoints; a fresh test process runs between those
samples. These are point observations, not continuous isolation or active
transport evidence. No real credential Apply/Start, edge registration, local
MCP operation, active update/recovery, keyboard-origin input or floating layout
is qualified by either run. The reported JUnit durations are not benchmarks.

## ABI, local artifacts and archive integrity

[candidate-abi.json](candidate-abi.json) pairs this exact observer and app with
zero missing types/methods/fields. **Five hidden framework methods remain
unverified.** Scope is symbolic DEX presence with superclass/interface lookup;
access, invocation kind, reflection and execution are outside that check.
No baseline pairing or baseline execution is claimed here.

The [generator inventory](shared-abi-generated/inputs.json),
[generated rules](shared-abi-generated/rules.pro),
[TraceReferences rules](shared-abi-generated/trace.pro) and
[diagnostics](shared-abi-generated/trace.log) bind **75 kept types**.
The retained compiled archive independently matches **42 named classfiles** and
**four dependency models**; all eight XML model hashes and root attributes are
recorded in [verification.json](verification.json).

[local-artifacts.json](local-artifacts.json) records retained APK/idsig, mapping,
configuration, seeds, usage and compiled-model archive hashes. These remain in
the coordinator checkout's `.tmp/control-common-private-v6` and are not committed.
The compiled archive is **142,197 bytes**, **59 entries / 50 regular files**,
SHA-256 `68b3747b2da9837011a648872afa1489263df70c2d09dcfe24eb4e6b975dad2a`.

[manifest.json](manifest.json) binds every archived original to source and
stored hashes/sizes. Gzip members reproduce the original bytes exactly. Authored
README, verification and local-artifact inventory are also hashed; the manifest
excludes itself. Review found no credential token or authorization-proof values
requiring redaction in these supplied receipts, transcripts or public collectors.
No preference contents, screenshots, unrelated window dumps or APKs are copied
into Git. No build or phone operation was performed for this archive.

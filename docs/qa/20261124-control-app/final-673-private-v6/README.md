# Final439 private-v6: offline, network and normal-resume passes

All three actual runs on final QA
**`43960d5946cdb8fbf075b6f62ca3d0ebb3fa34d2e2a61f1dce95595416243628`**
pass one JUnit test and report **6/6 collector checks true**, exit **0**.
Each raw stream ends with framework code **-1** and verifies private observer
**`2deb9da6136ed4979f1c9a80122745570419eb20074bcfc1852e0e7cbe45c8b0`**,
QA certificate **`52e99e05…`**, app UID **10709**, app source **`67361ac`** and
library **`b264272`**. Observer source is **`1399105`**; the raw operator-source
label identifies the app, not a rebuild of the older observer.

| Run | JUnit | Sequential phases | Owned display / Activities | Raw bytes / SHA-256 |
| --- | --- | ---: | --- | --- |
| Offline existing history | **1 pass**, 3.59 s | 16 | **295 / 1** | **25,204** / `53878f5b541c367bf7d3e6561dfe98f2cd3e67718074d804b809487f81669fcc` |
| Network existing history | **1 pass**, 2.864 s | 15 | **296 / 1** | **23,850** / `320a3a2156e45720d984402ba41653de5e959dda21868acba67daf88415a384e` |
| Normal resume | **1 pass**, 3.848 s | 26 | **297 / 4** | **38,135** / `d05baa73ef944d6b0c4b281f64ced894e7f173c61065048df20116ac273fb945` |

These are bounded private-display functional results, **not performance
measurements, physical floating-window/IME acceptance, active recovery or
production deployment**. The historical empty-history failure and private-v4
normal-resume failure remain separate; these later passes do not establish the
cause of either earlier failure.

## Actual exercised flows

- **Offline:** `ControlOfflineExistingHistoryFlowTest` in
  `offline-existing-history` mode. The phase sequence records the explicit
  existing-history fixture, provider draft switching/hidden-draft Undo,
  request dependency/Undo, integrations opted out, rejected browser navigation,
  tab closure restoring the previous draft, and final-tab return to Home.
- **Network:** `ControlBrowserNetworkExistingHistoryFlowTest` in
  `network-existing-history` mode. It records public `https://example.com/`
  completion, title/address/security checks, same-document history, app Back,
  renderer Forward, tab switching and tab removal/restoration. **Renderer
  Forward is not the app popup action.** Normal browsing may update the public
  history title; no whole-preference-file preservation claim is made here.
- **Normal resume:** `ControlNormalAppResumeTest` in `normal-resume` mode.
  It records preserved-window retirement/inheritance and post-create/resume
  verification, draft recreation, preference persistence across Activity
  relaunch, final batch completion and cleanup.

All three collectors require one existing public example.com visit before
execution; these are explicit existing-history selections, not runs of the old
empty-history test with history cleared. The raw streams contain the named batch
completion and `owned_display_released=true`; displays carry flags **6276**.
The archive verifies ordered phase numbers and each JUnit start/completion.

## Evidence and limits

Exact compressed raw streams and summaries:

- [offline stdout](offline-v6-stdout.txt.gz), [offline summary](offline-v6-summary.json)
- [network stdout](network-v6-stdout.txt.gz), [network summary](network-v6-summary.json)
- [resume stdout](resume-v6-stdout.txt.gz), [resume summary](resume-v6-summary.json)

The [offline](run-offline-v6.py.txt), [network](run-network-v6.py.txt) and
[resume](run-normal-resume-v6.py.txt) collectors are preserved as inert source,
not executed by the archivist. Each uses the normal `ControlPrivateDisplayRunner`
through `/system/bin/am instrument -w -r --user 0`, with an exact single class,
mode, app/test hashes and `control-normal-app-v1` contract.

Four checks per run reproduce directly from raw output: one JUnit pass, no
failure marker, runner-reported cleanup and batch completion. The other two,
**primary samples equal** and **production process samples equal**, are retained
collector assertions. Their underlying before/after snapshots are not included
in this supplied packet and were not independently recomputed. The primary
comparison covers focus fingerprint, IME shown state and selected-IME
fingerprint. These are endpoint comparisons, not continuous isolation.
No private-flow listener or all-file equality claim is added beyond its summary.
There is no independent external AM/WM cleanup snapshot in this packet.

[verification.json](verification.json) records exact hashes, test identities,
individual JUnit completions, phases and the distinction between reproduced and
reported checks. It also fingerprints each original local operator-output
envelope and verifies that it contains exactly the supplied summary followed by
the exact raw stream and one extra terminal newline; redundant envelopes remain
local. [manifest.json](manifest.json) binds stored and original bytes.

No phone command, network request, build or test was run during archive work.
Raw streams retain the harness's public admission metadata, not a full
foreground/window dump; no screenshot, credential or receipt-proof value is
included. The separate [v8 contract result](../physical-floating-v8/README.md)
has 11 JUnit passes but **overall collector failure** and is not folded into
these three private-flow passes.

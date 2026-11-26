# Coordination release and installation checkpoint

This checkpoint is dated 27 November 2026 in Australia/Brisbane. The built
source is `4473ca799b1302b90f4e169805b005d7af260eb6`, with shared UI library
`cb8aac89a46c5ae3fe2e76e3e7c376c34f768fb3`. Later documentation commits do not
change that artifact identity. Whole-app acceptance remains incomplete.

## Completed

- The lease engine and native schema enforce 60-second claims/renewals and a
  300-second lifetime from the original start, including arbitrary topic names.
  Expired legacy leases are removed on dispatch/GC, even when the requested
  operation fails. Installation and non-UI operations require no UI lease.
- Python coordination tests passed 24 cases; the focused native messaging test
  passed. Native Android compilation and ordinary release assembly passed;
  assembly took 2m53s, with 102 tasks (21 executed, 81 up-to-date).
- The release was signed with the existing user-selected release key. Signature,
  manifest, payload, mapping, alignment and direct-parent-access audits passed.
  Actual APK contains the new topics payload and all three freshly built native
  executables. A post-build receipt defect was corrected through an additive
  verifier; the original producer, reviews and terminals remain intact.
- Current QA app `8cefa17e…` and matching test APK `9bb58016…` are installed and
  hash-verified. Fresh package absence superseded the historical QA9051 hold.
  QA launched without a crash into connection setup. Subsequent external/user
  activity changed its window; that state was preserved. Android instrumentation
  has not run, and this is not whole-Home or performance acceptance.
- The policy was relayed on CM/DC coordination topics and shared memory. GC
  completed. No foreign live lease was force-released merely because it was old.

## Exact production update result

One normal `pm install -r --user 0` attempt was made with the actual signed
candidate. Android returned `INSTALL_FAILED_UPDATE_INCOMPATIBLE`: the existing
package's signatures do not match. Exit1 and a separate empty closed EOF were
retained. Before and after, production remained UID10382, APK
`c3bf3651366b3e34338917894afec88111561c5bdc7bb4633744d465ae5b6709`
(34,241,223 bytes). CM stayed connected with root, Android and Termux available.
No uninstall, reset, data clearing, grant change, signature bypass or retry occurred.

The current selected keystore contains only certificate
`3866bc43d3dd58bc0cfa9c716a93aaa6f34abdfaa7315a3b924079397d1decfe`.
Retained installed-release records identify the historical `7ec1120a…49ffea`
identity. Its known cloud signing directory is absent; no available matching key
or accepted rotation lineage was established. The platform rejection is actual
evidence; historical certificate records are not represented as a new extraction.
The attempted public certificate extractor failed strict parsing and its failure
remains in the cloud evidence. It was not used to make an identity decision.

The new lease enforcement is built and signed, **not deployed in the production
CM app**. Agents are following the communicated policy meanwhile. The next
in-place production update needs legitimate signing continuity with the installed
app; forcing replacement would violate data/authentication preservation.

## Deliverable and remaining work

Signed APK: `c4a426b3357286d08202d567435f8e67129f61f02e182de384f7f4987b3a03c6`,
35,764,563 bytes. Release ZIP: `3ce95ae9bb2352017d413d57fcbb7a89605db1d89af914bb1fe4e322a4054e5e`,
37,521,300 bytes. [Delivery receipt](delivery.json) binds every archive member.
The ZIP is a release artifact, not a claim of compatibility with this installation.

Installed whole-screen/theme/keyboard/accessibility flows, live Android
Cloudflare/ChatGPT consent, and equivalent live performance remain unverified.
Retained cloud component results are not relabeled device results; 149 QA lint
warnings and earlier failed commands remain recorded. No RD/DC build or general
filesystem work was performed. No owned phone job or UI lease remains pending.

[Manifest](manifest.json) binds all copied public receipts. Full source logs,
review history, cache preservation and prior signed artifacts remain in their
original cloud locations.

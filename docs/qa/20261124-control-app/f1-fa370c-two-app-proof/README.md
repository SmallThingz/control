# F1 candidate: completed two-app offline identity proof

Completed **2026-11-24 23:29:56 UTC**. This accepts original-symbol and
declaration identity for the exact pairings below. Runtime, physical flows,
performance and production readiness remain **unaccepted**.

| Role | Exact identity |
| --- | --- |
| Candidate | `e0477f3824f6d75fea817844c328527701163b0003fe84be5ac483d495b61e53`, 34,564,441 bytes; Control `fa370c215c4c441ea05ada59a601b2ed08c8e484`, library `a0e6cc74e6a5b16e4a4717e614d08aadab02ba88` |
| Baseline | `eae025ec3b49f729c2c379504bb19eb20378b7980a0bb61c8dba72f796894c79` |
| Retained observer | `9b752d1cc2ad53cd0ec13a736d34eb35631da5462e5b267c3be1a68c88ba6f6f`; observer source `adffb568dc02518e9e5538bf7fd04a9063756d4e`, library `e17bec64e38a2d4f1758f993dc1199a57b321a1a`; original build target e4/f233 |

The [accepted receipt](canonical/original-symbol-review-f1.json) is SHA-256
`9c378e6b6122a814995687f59ab493d4062d1774a7fc1a19376b6bba6b3f2b52`.
The [binder receipt](canonical/original-symbol-review-f1-binder.json) is
`aaf996a87502b1ec0447cfcbbabff5cac113376a1a564583590332f45b789e3d`.
The [sealed result](canonical/proof-result.json) is
`ca314ff08545a26e32c28854c82bd5f8c78ef339ee8432c6f4e6aaaedd1830e1`.
The accepted schema's `source_commit` means the **candidate target**; observer
source and library are explicit separate fields.

Fresh base, typed and combined checks cover both apps. Each pairing accounts for
67 members: 45 explicit typed identities and 22 omissions established by the
combined original-JAR, inverse-mapping and actual-DEX proof. Both linkage checks
have zero missing entries; identity checks have zero other gaps or inverse
collisions. The binder's positive predicate passes and all four negative controls
reject. Acceptance, binder and seal each exit **0**.

The base **exit 2** preserves the missing original baseline compiled R8
configuration. Typed **exit 2** preserves the omitted-entry intermediate; the
separate combined proof exits **0**. Five hidden SDK methods remain unverified.
No invocation, reflection or device behavior is established by these receipts.

The candidate's fresh capture contains 42 compiled test classes, eight app/test
model files and 48 resolved runtime JARs. These candidate classes are separate
from the retained 44-class observer capture. Actual NativeUI comparison finds
three changed class files within the icon-button family, including metadata
changes, and none outside that family. No observer export or build was rerun.

Only hash-equal runtime/platform path keys in retained ABI inventories were
adapted for RD. Original archives, model bytes and reference-export metadata
remain unchanged. Exact retained reader classes and R8 bytes were reused without
compilation or control-suite reruns. The different RD Java launcher is explicitly
bound. Independent source reviews are retained under [reviews](reviews/).

Original failures remain under `preparation/`: the oversized transfer command
was rejected before execution; an initial stage-wrapper argument failed to
dispatch its child; and the first input-preparation source lacked explicit
retained-origin pins. Separate corrected invocations and reviewed v2 source
preserve those outcomes. No prior failure was relabeled as a pass.

The canonical RD directory is
`/mnt/downloads/dev/ai/control/.tmp/f1-fa370c-proof-heis/canonical`.
Large APKs, JARs, compiled payloads and raw producer packets remain at their
receipt-bound RD paths. This archive contains public source, small receipts,
logs and compressed proof results; no device dumps, screenshots or credentials.
[manifest.json](manifest.json) binds 80 transferred files; both stored and
original hashes were checked (160 checks). [local-additions.json](local-additions.json)
binds the independent reviews and pre-execution transfer failure. The producer
build/sign archive is separate. New composite-observer source `3d8c0c57` and its
future APK are outside this proof.

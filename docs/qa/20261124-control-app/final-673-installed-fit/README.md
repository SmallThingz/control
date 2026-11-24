# Final 673 QA signing, inactive update and manual Home fit

Signed QA **`43960d5946cdb8fbf075b6f62ca3d0ebb3fa34d2e2a61f1dce95595416243628`**
passes the retained packaging/signature audit and was installed over old QA
`9beca481…` with **12/12 update checks passing**. A subsequent normal,
non-instrumented launch produced readable Home content in the requested floating
layout. The single owned-task removal returned exit 0; its immediate
`gone:false` observation is preserved separately from later read-only absence.

This is an **inactive-service update and manual Home-fit result**. It does not
qualify active recovery, new provider consent/calls, private-flow reruns, the v8
observer, performance or production deployment. No screenshot, APK, credential,
raw unrelated foreground or full system dump is copied into this packet.

## Exact artifact and operator checks

The [signing receipt](signing-receipt.json) binds source
`67361ac238073f0810562f89a7963f65b5189846`, library
`b264272fba049b51ff157d997f3599c96a60fcba`, unsigned SHA-256
`46a136e80194bde483d7063b94b918fa712a9f7e338649f7be2922f3af63d734`
and the **34,564,441-byte** signed APK above. Its recorded `installed:false`
describes the signing-time observation at **17:35:57 UTC**; the later device
receipt establishes installation. The original receipt is not rewritten.

[app-audit.json](app-audit.json) records **pass**, package
`app.smallthingz.control.uiqa.cloud`, version **36 / `0.1.0-uiqa.cloud`**, QA
certificate SHA-256
`52e99e059ac6720c9e09ff33766dca5eb90d97cead0ffa3566c60f18c7d01654`,
non-debuggable, non-test-only, shell-profileable, no bootstrap credential assets,
and **15 arm64-v8a native libraries** with 16 KiB packaging checks.
[signer-verification.txt](signer-verification.txt) records v3 verification and
the matching QA certificate; this is not the production certificate.

Archive verification rehashed the actual local signed APK, checked duplicate
ZIP entries and compared all 15 native ZIP entry names/sizes/compression metadata
with the audit. It checked the audit's ELF alignment records and the supplied
signer receipt; it did **not** rerun signing, the audit or the ELF parser.

Two operator-side failures remain explicit:

- The initial signing script required equality of the entire unsigned and
  signed ZIP entry sets. Signing added exactly the three recorded v1 metadata
  entries, `META-INF/ANDROIDD.RSA`, `META-INF/ANDROIDD.SF` and
  `META-INF/MANIFEST.MF`. The corrected receipt states that every unsigned payload
  entry remained unchanged. Archive review confirms the added entries exist;
  it does not independently recompute equality against the unsigned APK.
  The v1 metadata entries do not change the signer's recorded v3 verification.
- The coordinator reports an initial audit expected default version `0.1.0`;
  correcting the expected QA version to `0.1.0-uiqa.cloud` produced the retained
  passing audit. The initial error stream is not supplied as a local artifact.

Neither operator assertion is classified as an app failure. The exact unsigned
cloud duplicate was previously removed by root after retention elsewhere;
[unsigned-duplicate-cleanup.json](unsigned-duplicate-cleanup.json) records the
RD path and retained reconstruction inputs. It is retained, not lost. This
archive performed no APK copy, deletion, signing or build action.

[common-v7-abi.json](common-v7-abi.json) binds this app to observer
`2176278e…`; [private-v6-abi.json](private-v6-abi.json) binds it to
`2deb9da6…`. Both record zero missing types/methods/fields, with **five hidden
framework methods unverified** in each. These are symbolic presence checks,
not access, invocation, reflection or execution proof. The analyzer was not
rerun for this archive. The actual final RD resolved-model/eight-JAR proof is
separately retained in `.tmp/control-final-673/build-evidence/resolved-model`
for the shared-symbol reviewer; this packet does not substitute ABI presence
for that review.

## Actual inactive-service update

[device-receipts.json](device-receipts.json) is an explicitly **derived QA-only
projection** of the 22,333-byte original envelope, SHA-256
`19d7f6576b0e7c3aca760d440880f538989d586c94243537225da68d88209919`,
retained at `.tmp/control-final-673/device-install-fit-receipts.json`.

The exact one-shot install invocation was:

```text
/system/bin/pm install -r --user 0 /data/local/tmp/control-qa-active-recovery-20261124/control-final-673-uiqa.apk
```

It returned exit **0**, `Success`, empty stderr. Before/after samples are
**3,864 ms** apart: old hash `9beca481…` becomes `43960d59…`, QA UID **10709** and
all **five** preference-file hashes/sizes/owners are preserved. All 12 original
checks were independently reproduced by executing only the pure comparison
definitions from collector SHA-256
`8cd277547dbeb00ca0ee3eb7c9de4a3c44900c72b1736d2657b2c577819ba7e2`.
No phone collector was invoked during archive work.

QA service and ports **18765/18766** are absent at both update endpoints.
An app process appears in the post-update sample: **PID 17582**, start ticks
**46126382**. Thus “inactive” here refers to service/listeners, not an assertion
that the QA process stayed absent. This is an update between different APKs,
not a same-APK reinstall. The original comparison explicitly records
`runtime_recovery_established=false`. File equality is byte equality, not
complete semantic migration acceptance. Production identity, process and
8765/8766 listener checks concern point samples only.

[install-inactive.py.txt](install-inactive.py.txt) preserves the exact public
collector as inert source, including the expected APK and helper hashes.

## Normal floating launch and visual limits

The helper probe returned exit 0 with `launched=false`; the subsequent single
launch returned exit **0**, start result **0**. Invocation and result nonces
match. [qualify-floating-landscape90.py.txt](qualify-floating-landscape90.py.txt)
retains the exact launch collector, which requires rotation **1 / 90 degrees**,
no active recording or shown IME and an unchanged foreground before launching.
Its omitted preflight/task-sample files are not invented as additional raw
evidence; the supplied launch result and target record are retained.

| Target observation | Value |
| --- | --- |
| Task / UID / ActivityRecord | **8810 / 10709 / 83616145** |
| PID / start ticks in paired samples | **17582 / 46126382** |
| Provenance / Intent flags | root UID 0, `com.android.shell`; **`0x18000000`** |
| Display / windowing mode / rotation | **0 / freeform (requested mode 5) / 1** |
| Logical bounds | **[1020,80]–[2240,1910]**, **1220 × 1830 px** |
| Content / density | **421 × 631 dp / 464 dpi** |
| Coordinator-reviewed screen rectangle | **[1020,80]–[1716,1124]**, **696 × 1044 px**, approximately **0.57 scale** |

The unique target record is resumed, visible and not finishing. Selected target
window metadata reports a surface ready for display. Binder/session pointers,
locale and the raw task block are omitted from the committed projection.

[floating-fixture.json](floating-fixture.json) retains root's visual observation:
Home controls readable, Settings and Start reachable, complete window visible,
**no resizing or input**. The ordinary first-observed screenshot remains
**phone-only**, SHA-256
`37cbf9c5236b70283c3e6855ca6b6b15c0de097a4572b786d98425e08d111a16`.
This archive neither views nor independently rehashes it. Physical fit/scale is
attributed to that review; it is not inferred solely from logical geometry and
is **not a compositor first-frame assertion**.

## Cleanup: three distinct observations

1. The [initial collector](cleanup-floating-landscape90.py.txt) matches exactly
   one space in `Hist #0`. The captured record contains `Hist  #0`, so source-only
   replay of that regex yields no match. Its guard precedes the first external
   command and removal. Root reports the attempt failed there before action;
   its original error remains in root's JS store and is not copied here.
2. [The v2 collector](cleanup-floating-landscape90-v2.py.txt) changes only those
   regex whitespace matches to `Hist\s+#0`; all ownership/provenance guards remain.
   The coordinator reports one `/system/bin/am stack remove 8810`. The exact
   cleanup receipt records exit **0**, empty stdout/stderr, original
   ActivityRecord **83616145**, but immediate **`gone:false`**. This also makes
   the collector's terminal `gone` assertion false; no numeric outer collector
   exit is supplied, and the receipt is not rewritten as an immediate pass.
3. The exact read-only completion receipt records **`absent_at_followup:true`**
   for **8810** at **2026-11-24 17:44:35.055407 UTC**, explicitly after that single
   removal and with **no second removal**.

QA files, QA identity/process endpoint, production samples and listener samples
match across the fit's before/after-removal pair, **205,157 ms** apart. QA service
remains absent. The later completion receipt establishes task absence only; it
does not add another file/listener sample or prove process death. No unrelated
foreground text is retained or continuous focus-isolation claim made.

## Archive checks and scope

[verification.json](verification.json) records artifact binding, 12 reproduced
update checks, target/nonce/geometry checks, both regex outcomes and preservation
of the immediate and delayed cleanup observations. All **477** JVM-v3 source
hashes also match the final build's captured source inventory.
[manifest.json](manifest.json) distinguishes byte-exact public originals and
inert source from the minimized device projection. Original hashes bind omitted
rows; minimization does not imply those rows were absent on the phone.

The historical private-v6 passes on old `9beca481…` are not results for this new
app. New offline/network runs and rotation-1 v8 observer qualification remain
outside this packet until their actual receipts are archived.

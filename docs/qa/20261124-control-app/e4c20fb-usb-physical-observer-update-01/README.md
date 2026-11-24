# USB physical observer replacement: actual installation evidence

The actual [check](receipts/check.final.json), [stage](receipts/stage.final.json)
and [install](receipts/install.final.json) receipts record `readonly_compatible`,
`staged` and **`replacement_verified`**. Root reports all three helper operations
terminated with exit **0**, replacement completed **2026-11-24 21:59 UTC**.
The retained [package-manager result](receipts/install-pm.result.json) directly
records exit **0**, drained output and [Success](receipts/install-pm.stdout),
with empty stderr. Outer helper exit codes are root-reported; they are not fields
in the final phase JSON files.

The [installed observer](receipts/install.after.json) is
`app.smallthingz.control.uiqa.cloud.test`, SHA-256
**`a78a1dfa20f36fe1a28a1cf936b2b5cad0a246265db1aebc7f25ca314bfa3be6`**,
**832,289 bytes**, user-0 **UID 11522 retained**. It replaces the exact
**2fc8 / 832,289-byte** predecessor with the same certificate and version
representation. Registered instrumentation changes from `ControlPrivateDisplayRunner`
to **`dev.aicore.app.phone.qa.ControlPhysicalRunner`**, targeting
`app.smallthingz.control.uiqa.cloud`. The [dispatch record](receipts/install-pm.unknown.json)
binds only `pm install -r --user 0` and the exact staged APK. Original unknown
receipts remain alongside terminal results; none authorize replay.

The [signed audit](artifact/signed-observer-audit.json) preserves observer source
**`dd3080a48a7a317eb1b7935ba13021ab46a8fe1a`**, target source
**`e4c20fbc9f47c9e24ac130fb42bb85cf97798ed9`**, and library
**`e17bec64e38a2d4f1758f993dc1199a57b321a1a`** separately. The retained
[manifest](artifact/manifest.txt) and [signer report](artifact/signer-verification.txt)
bind certificate **52e99e...**, non-testOnly and absent versionCode/versionCodeMajor
attributes. Geometry **1000 x 1600 / 421 dpi / rotation 0 / display 0** is audit
metadata, not runtime qualification. No signing/build verification was rerun here.

All **four install comparisons** are true: device, observer UID, target public
identity and production public samples. The copied before/admission/after records
independently agree for target **f233 / 34,564,441 bytes / UID 11519** and production
**UID 11316**. Check/stage also retain identical predecessor identity. Empty
production primary process/service samples have recorded completion boundaries;
discarded foreign metadata is not claimed absent. Endpoint equality does not
prove continuous isolation, kernel process birth or private-data preservation.

Root's [pre-install inactivity record](receipts/root-preinstall-inactivity.json),
**21:59:36.115611 UTC**, attests no QA tasks/windows and no active instrumentation.
It is root's observation record, without a raw UI transcript or a new archivist
device observation. No whole-phone-idle condition is inferred.

The exact [updater](helper/observer-update.py), **14,302 bytes**, SHA-256
**`bdd16867b46461355e5f3d4fd5c348b1226f49cf022a5d7ecab02b56521ce655`**,
is bound to commit **`1c6939419f9f879be3717443dd6e035841b7152b`**. It reuses the
unchanged [f6 engine](../e4c20fb-usb-install-01/helper/usb_stage_install.py).
Kant's [final exact-source review](reviews/bound/review.json), SHA-256
`73451a71bd112c389c442059cd2a8333f988929271476163b516f5354e6ed835`,
is **clear**. Preparation/artifact reviews and the narrow delta evidence remain
byte-identical, including their historical pending labels.

Retained [final host results](helper/observer-update-bound-tests-03.result.json)
record **12 PASS / 0.311s / exit 0**; the separate four binding-delta tests are
also preserved. The earlier ten preparation passes belong to source **6b8825**
at commit **c2facd8**, retained in the original working evidence and referenced
by the bound validation. These invocation counts are not aggregated. No tests
or helpers were rerun for this archive.

[Transfer record](host-transfer.json), [static inputs](static-inputs.json),
[verification](verification.json) and [manifest](manifest.json) bind **28 original
host receipts / 55,858 bytes** plus the selected source, reviews and audit files.
Only scoped public metadata is copied; no APK, raw global dump, private UI,
hierarchy, screenshots or app data is included. The [original 2fc8 installation
archive](../e4c20fb-usb-private-observer-install-01/README.md) remains unchanged.
The [archive format check](archive-format-check.json) preserves its initial
whitespace finding: two unchanged blank context lines in the original unified
diff. That evidence remains verbatim; every other archive path checks clean.

This packet establishes bounded replacement evidence only. Physical IME,
observer execution/ABI, frame diagnostics, baseline compatibility, strict
campaigns, performance and production acceptance remain separate. Root alone
performed device actions; the archivist read retained host files only.

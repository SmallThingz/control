# e4 QA signed and installed by inactive update

Signed QA **`f23305fa1652303d7d1855ffece459188a9dafc9c168459f54f138badf023c4e`**,
**34,564,441 bytes**, is reported installed by the completed normal inactive
update. Source remains app **`e4c20fbc9f47c9e24ac130fb42bb85cf97798ed9`** /
library **`e17bec64e38a2d4f1758f993dc1199a57b321a1a`**. This is QA installation
evidence, with **`runtime_recovery_established:false`** and
**`production_ready:false`** retained explicitly.

The [signing receipt](signing-receipt.json), verified **20:23:48.951282 UTC**,
binds the unsigned recovery APK **`682d8533…`** to the signed hash above and QA
certificate **`52e99e059ac6720c9e09ff33766dca5eb90d97cead0ffa3566c60f18c7d01654`**.
Signing and audit exits are **0**. The [public signer log](signer-verification.txt)
reports v3 verification; the receipt reports unchanged unsigned payload entries
and 16 KiB zipalign success. The [bounded audit](app-audit.json) passes in preview
mode for **`app.smallthingz.control.uiqa.cloud`**, version **36 / 0.1.0-uiqa.cloud**,
non-debuggable, non-test-only, shell-profileable, no bootstrap credential assets.
No signer/auditor was rerun by this archivist.

The [upload receipt](apk-staging.json) reports `status:ok`, with the exact signed
hash and size. Root separately reports phone-upload hash verification. The later
[inactive-update result](inactive-update-result.json) has **exit 0**, closed
output and **12/12 collector comparisons true**: same boot, preserved/isolated
QA UID, expected installed hash, onboarding hash observed, stable QA file hashes
preserved, production identity/process/listener sample equality and presence,
and inactivity before/after. No changed QA files are listed; this is a replacement,
not a same-APK reinstall. Root places completion **around 20:28 UTC**; the public
summary has no completion timestamp, so no exact second is inferred.

Before/after snapshots are not included here. These operational comparisons are
**collector-reported**, not independently reproduced by this archivist. Byte
equality is not semantic migration acceptance; an observed onboarding-file hash
does not establish an owned fresh onboarding flow. Production equality covers
endpoint samples, not continuous isolation or authenticated active recovery.

Earlier `installed:false` fields in signing/staging receipts remain unchanged as
their earlier checkpoints; the later update result records installation. The
[QA recovery](../e4c20fb-rd-build-recovery1/README.md), retained JVM tests and
[original failure](../e4c20fb-rd-build-attempt1/README.md) keep their own outcomes.
Root reports **two launcher guard gaps fixed, not yet executed**; this is an
attributed review status, not launcher runtime proof. Physical flow, IME,
performance, active recovery and production acceptance remain open.

[Verification](verification.json) passes **12/12 new receipt-consistency checks**,
separate from the twelve reported device comparisons. [Manifest](manifest.json)
binds nine exact public originals and the authored account. No APK, credentials,
screenshots, raw unrelated phone metadata or historical archive sweep is included.

# Physical floating v7: observer built, device execution pending

The observer build **passes in 3m 14s**, exit **0**, with unchanged source
**`7bab758f27b391598d775cc8bee8c25c12b58bca`**. All **543 captured input hashes**
independently match that commit. The signed test APK and its bounded symbolic
ABI pairing against installed app `9beca481…` are verified below.

At this handoff, root reports the observer uploaded and its phone hash verified,
with **no installation or execution yet**. No device receipt file was supplied
for this bundle. The preserved [v6 IME failure](../physical-floating-v6-ime-attempt2/README.md)
is not established as fixed by this build. No physical UI, keyboard-origin input,
performance or active-recovery pass follows from these static results.

## Completed source, build and signature evidence

[source-before.json.gz](source-before.json.gz) records start
**2026-11-24 16:43:00.309081 UTC**;
[build-result.json](build-result.json) records completion at
**16:46:15.100884 UTC**, exit 0 and `source_unchanged=true`.
[build.log.gz](build.log.gz) contains `:app:assembleUiQaAndroidTest` and
**BUILD SUCCESSFUL in 3m 14s**. No build or compiler was invoked for this archive.

[artifact-identity.json](artifact-identity.json) binds signed observer
**`2176278ef6f70b31a291cde4fc09e2c5439da5aae2b904548be32d6772307796`**,
**832,289 bytes**. Archive work independently rehashed the retained APK and
reverified its signature. [signer-verification.txt](signer-verification.txt)
records one v3 signer, certificate
**`52e99e059ac6720c9e09ff33766dca5eb90d97cead0ffa3566c60f18c7d01654`**.
The raw build-APK hash `7f7a2a62…` is preserved as recorded; that raw APK was not
independently rehashed.

## Exact old-app pairing and limits

[candidate-abi.json](candidate-abi.json) pairs the observer above with app
**`9beca4817e478905cc541a1e2905eee2cf16d45b8aff810d25f121223067b499`**
and reports **zero missing types, methods or fields**. It includes **five hidden
framework methods unverified**. The scope is symbolic DEX presence with
superclass/interface lookup; access, invocation kind, reflection and execution
remain outside the check.

The old app comes from source `0948e62a0f6edccc3f3e08d0c52c616c10986b26`,
library `b264272fba049b51ff157d997f3599c96a60fcba`. It remains distinct from the
new feature code and this observer's build source. No new app APK is accepted
or installed by this packet, and no new-feature runtime coverage is inferred
from a pairing against the old app.

Root reported shared-ABI trace generation still in progress when supplying
these receipts. **No `shared-abi-generated` files or completion claim are
included here.** Existing filenames alone are not treated as a completed trace.
The local compiled archive inventory contains **59 members / 50 regular files**,
including 42 classfiles and eight XML models. That inventory is not a completed
generator-to-classfile/model hash comparison.

[local-artifacts.json](local-artifacts.json) records hashes and sizes for the
retained APK/idsig, compiled archive, mapping, configuration, seeds and usage
under `.tmp/control-common-physical-floating-v7`. These files remain local;
no APK, compiled binary or mapping is copied into Git.

## New-feature stage remains separate

The [595-test JVM pass](../plugin-candidate-jvm/README.md) remains bound to
**`2a4d310`**, before subsequent fixes. Root has since integrated client budget
change **`ae738da`**, PhoneSession **`1c79a23`** (origin `515e928`) and fixture
**`1d7e829`** (origin `3bb9156`). JVM v2 is reported starting in
`.tmp/control-plugin-candidate-v2`; no result from it is included here. The new
main app build is planned after that run passes. The preceding
[combined app build failure](../plugin-candidate-build-attempt1/README.md) remains
preserved, with no accepted APK or device install from that attempt.

[verification.json](verification.json) separates archive checks from root's
reported upload and pending stages. [manifest.json](manifest.json) binds exact
original and archived hashes/sizes; gzip members are lossless. Authored records
are also hashed, and the manifest excludes itself. No test rerun, phone action,
source edit or binary transfer was performed during archive work.

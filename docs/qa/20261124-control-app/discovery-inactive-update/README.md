# Discovery candidate: inactive QA update

The coordinator installed signed QA `9beca4817e478905cc541a1e2905eee2cf16d45b8aff810d25f121223067b499`
over the older 52e QA `34dd5021e819eacdceee5deafc0ba760018063d9764b266a09fbc77b938c53f8`.
All **12 inactive-update comparison checks pass**. This is an actual APK
replacement, not a same-APK reinstall. It establishes preservation of the
captured files and sampled identities; it does not establish active recovery.

## Invocation and collection provenance

The coordinator reports exactly one invocation:

```sh
pm install -r --user 0 /data/local/tmp/control-qa-active-recovery-20261124/control-discovery-uiqa.apk
```

[install-invocation.txt](install-invocation.txt) preserves that exact command as
reported by the coordinator; it is not reconstructed terminal argv evidence.
[install.json](install.json) preserves exit 0, `Success`, and empty stderr.
No installation or phone operation was repeated to prepare this archive.

The collector is [scripts/qa_recovery.py](../../../../scripts/qa_recovery.py),
SHA-256 `8cd277547dbeb00ca0ee3eb7c9de4a3c44900c72b1736d2657b2c577819ba7e2`.
That hash was measured **after the device run**, then independently matched
during this documentation work. It is not a pre-run or device-executed-byte
attestation. [collector-source.json](collector-source.json) records the source
size, matching Git blob and revision, and this timing limitation.

## Observed result

[before.json](before.json) and [after.json](after.json) sample
**2026-11-24 15:32:40.844 UTC** and **15:32:46.126 UTC**, respectively:

- QA UID remains **10709**, distinct from production UID **10382**. QA version
  code remains 36; its APK hash changes to the exact audited discovery artifact.
- All **five captured preference files**, including `rc.onboarding.xml`, retain
  identical bytes, hashes and owners. The comparison has no changed files.
- QA has a different PID/start identity afterward. No QA bridge service or
  listener on **18765/18766** appears in either sample. “Inactive” describes the
  backend/service, not absence of an app UI process.
- Production APK hash, UID, version code, PID/start identity, and loopback
  **8765/8766** listener UID/inode identities match across the two samples.
  This is point-sample equality across **5.282 seconds**, not continuous uptime
  or isolation proof.

[compare.json](compare.json) was reproduced exactly with the retained collector
and the expected after-APK hash. Byte equality does not establish semantic
migration correctness, credential persistence or authenticated operations.
The coordinator reports no entered provider token and no active QA service;
this run therefore cannot qualify service restart or transport recovery.

## Artifact and failure boundaries

The installed hash matches the retained [QA artifact identity and audit](../discovery-candidate/README.md).
QA uses certificate `52e99e059ac6720c9e09ff33766dca5eb90d97cead0ffa3566c60f18c7d01654`.
The separate [production signing qualification](../discovery-candidate-signing/README.md)
binds release `c2f6adc1…` to certificate `7ec1120a…`; it does not record a
production installation. The production APK sampled here remains `c3bf3651…`.

The later [private-v4 normal-resume attempt failed](../discovery-normal-resume-attempt1/README.md).
Its exception, missing JUnit pass and missing cleanup receipt are preserved
separately and are not overridden by these update checks.

[manifest.json](manifest.json) hashes all files in this bundle except itself.
The four original JSON receipts remain byte-for-byte unchanged. The invocation,
collector provenance and README are authored documentation with their evidence
sources explicitly stated. No credential values, APKs or private app files are
included.

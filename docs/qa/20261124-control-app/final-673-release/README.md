# Final 67361ac release build and public audits

The retained release build **passed**, exit **0**, with **BUILD SUCCESSFUL in
7m 38s**. Release lint XML contains **150 warnings, zero errors/fatal issues**.
This packet qualifies bounded build/signing/packaging observations only.
**Production readiness, publication, deployment and runtime qualification are
not established.** The producer explicitly reports `mode: preview`,
`production: false` and `published: false`; those fields remain unchanged.

| Identity | Exact value |
| --- | --- |
| Frozen source | `67361ac238073f0810562f89a7963f65b5189846` |
| Library | `b264272fba049b51ff157d997f3599c96a60fcba` |
| Signed release APK SHA-256 | `d9ed757dc6097fb1773cde825a2f3d852b50e7c7b2f0e767caf01caa83bc3da7` |
| APK size | 34,490,539 bytes |
| Package / version | `app.smallthingz.control` / 36 / `0.1.0` |
| Certificate SHA-256 | `7ec1120aabe42899d857c04fe90e24d4586cf3c4201b8a05b5dbcfb4ce49ffea` |
| Mapping gzip SHA-256 | `07864a17427ca18a06f9fda66ca5269efe0cd4e51a2e956cdaf6aaa3f31f724e` |

## Actual completed build

[Final results](build/results.json) retain both completed QA and release argv,
exit codes and timestamps. Release ran **17:35:19.343539–17:42:59.354417 UTC**
on 2026-11-24 with `:app:lintRelease :app:assembleRelease`.
[Release log](build/release.log.gz) retains all **12,026 bytes**, original
SHA-256 `f67c37bcd4993cb5f714be702062585585530ff65d5f4f6adb2cd8c2689155da`.
Its reported 7m 38s differs from the approximately 460-second outer interval;
neither duration is an application benchmark. Vital-lint tasks are logged as
**SKIPPED**; the separate full `lintRelease` task completes successfully.

[Release lint XML](build/lint-results-release.xml.gz) retains **160,479 bytes**,
SHA-256 `3cc5c35e84cbe801c54c7bb8d4426c1561fcf5200e9c65d4fa28df46c79fb26c`.
The issue counts are parsed from XML, not inferred from the success exit.
[Final provenance](build/provenance.json) ends at **17:43:01.791982 UTC** and
reports `source_differences: []`. All **1,263** entries in the
[source inventory](build/source-hashes.json.gz) match frozen Git blobs and the
[earlier QA inventory](../final-673-qa-build/source-hashes.json.gz).
[Toolchains](build/toolchains.json) retain exact producer versions.

The earlier [QA-only snapshot](../final-673-qa-build/README.md) remains immutable:
its missing release entry/finish field reflect its earlier capture. Likewise,
the retained [unsigned receipt](build/release-unsigned-receipt.json) says
"full lint and signing pending" at that intermediate checkpoint. Final results
and signed audits add the later outcome; they do not rewrite those originals.

## Signed artifact and audit limits

Both the [signing audit](release/control-arm64-v8a-release.json) and
[current-product audit](release/control-arm64-v8a-current-audit.json) report
`result: pass` for the exact APK above. They record non-debuggable,
non-test-only, non-profileable packaging, no bootstrap credential assets,
arm64-only native libraries and 16 KiB load-segment alignment. The current audit
also records the pinned tunnel binaries/notices and embedded Python payload.
The certificate subject is `CN=RC Preview, OU=Local Preview, O=SmallThingz`;
the audit's preview label is retained, not renamed as deployment approval.

[Source receipt](release/source-receipt.json) binds source, provenance, APK,
mapping and audit hashes; signing is recorded at **17:43:17.445338 UTC**.
[Signing output](signing/release-sign.log) reports signed/audited and unpublished.
The empty [current-audit log](signing/release-current-audit.log) is retained;
the structured audit supplies the actual result.

At **18:16:38 UTC**, a bounded, read-only RD capture independently hashed the
exact signed APK and mapping at their recorded paths; both match these receipts.
[Capture receipt](rd-supplement.json) also binds stable reads of the release log
and XML. No signer/auditor/build was rerun, no APK or mapping payload copied,
and no device/process action occurred. The 199-test native host result at
`626cd0c` remains [separate test evidence](../native-626cd0c-final/README.md),
with the earlier 198/1 failure still unclassified.

## Retention

The existing **66,243-byte** public transfer archive has SHA-256
`a36c61062a9ff6cf78be0af71b9da112bc564d204e9aa01b8394d7ea844dc2c5`.
All **11** allowlisted source files match the
[original public export manifest](public-export-manifest.json) and
[transfer receipt](transfer-receipt.json). Source hashes are compressed losslessly
here; [manifest.json](manifest.json) binds stored and original bytes.
The raw log/XML supplement was retrieved separately and is not retroactively
claimed as part of that original transfer.

Only these public files and derived checks are committed. Private credentials,
keys, APKs, mapping payloads and unrelated `.tmp` contents remain outside Git.
See [current evidence](../final-evidence-index/README.md) and
[pending gates](../final-evidence-index/PENDING_GATES.md) for installation epochs
and the outstanding runtime/acceptance work.

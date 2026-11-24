# Retained 107 release: signed, audited, unpublished

Pascal's terminal receipts record successful release build, signing and bounded
packaging audits for app **`10707630765ddbe92544a5a4858d6809295f4015`** / library
**`e17bec64e38a2d4f1758f993dc1199a57b321a1a`**. The artifact is historical while
the replacement source freeze is qualified. It was **not published, transferred
as an APK to cloud/CM, deployed or accepted for production** by this work.

| Receipt | Actual result |
| --- | --- |
| [Build terminal](terminal.json) | Gradle `lintRelease assembleRelease` exit **0**, finished **19:28:48.578285 UTC**; wrapper exit **0**, completed **19:29:00.683480** |
| Lint | Terminal severity summary **150 warnings**; [completed handoff](completed-handoff.json) explicitly records **zero errors**. Full XML/log remain hash-referenced on RD |
| [Signing terminal](signing-terminal.json) | Wrapper and all **five** commands exit **0**; final completion **19:29:56.763465 UTC** |
| Signed APK on RD | **`c8febafa695a0a1de2e1717908cdc81a5c116019044c85b01c88251586270ad1`**, **34,490,539 bytes** |
| [Public signer log](logs/public-signer.log) | v3 signature verifies; certificate **`7ec1120aabe42899d857c04fe90e24d4586cf3c4201b8a05b5dbcfb4ce49ffea`** |
| [Preview audit](artifacts/control-arm64-v8a-release.json) and [current production-mode audit](artifacts/control-arm64-v8a-current-audit.json) | Both **pass**; package `app.smallthingz.control`, version **36 / 0.1.0**, non-debuggable, non-test-only, not shell-profileable, no bootstrap credential assets, arm64/16 KiB packaging checks |
| Mapping binding | Gzip mapping **`2e01292e9a2985d7b51d5ae97822212a1da428b86cdf0b8ddac526f11145d034`**, **1,512,924 bytes**, agrees across public receipts; uncompressed hash **`e1f724c7f1b90b05734617493a63bda8fe743d9e8a03b9cb061df548c896fff8`** supplied by RD |
| RD payload/pairing account | **121 original payload entries unchanged**, three signature entries added, mapping ID **`9b07129fc8748116f7ee5ef2b85b2664eff24e6677028e66275017c2cd25e144`**. Full pairing record remains on RD, hash **`8f55eb7d51266af8371a0b256d691d3e286260fa384d2ff910719017464477cc`** |

The [source receipt](signed-release-source-receipt.json) records matching
before/after source hashes and protected-QA preservation. Those source/APK/
mapping/payload facts are RD producer bindings, not independent payload rehashes
by this archivist. The small packet contains **14 exact public originals**:
12 supplied public files, the completed handoff, and the original
[failed transport attempt](transfer-attempt1.json). That read-only wrapper
stopped before cloud writes; its underlying terminal result remains
**unclassified**. It did not repeat the build or signing.

[Local verification](verification.json) passes **19/19** receipt consistency
checks, including all **11** transport-manifest members and the **10** available
capture-manifest overlaps. The [RD capture manifest](release-capture-manifest.json)
lists **50** entries; unavailable entries were not fetched or rehashed.
The compressed-transport hash is retained as supplied; verification here uses
the extracted public files. [Manifest](manifest.json) binds exact local bytes.
The public manifest log's two original trailing spaces (lines 114–115) are
preserved for hash fidelity; the authored-file whitespace check excludes that
one exact log rather than rewriting evidence.

The original build terminal's `SIGNING_PENDING` state and disposition's
`next_exact_freeze_supplied:false` are preserved as earlier checkpoints. The
later signing terminal resolves signing; the
[current qualification document](../../../CONTROL_PRODUCTION_QUALIFICATION_20261124.md)
records subsequent source changes. A production-mode static audit does not
mean production acceptance. No private signing material, APK, mapping payload,
screenshot or unrelated phone content is archived; no older hash sweep or
build/sign/audit rerun was performed.

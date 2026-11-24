# e4 release: built, signed and audited; unpublished

Frozen app `e4c20fbc9f47c9e24ac130fb42bb85cf97798ed9` and NativeUI
`e17bec64e38a2d4f1758f993dc1199a57b321a1a`, built in
`/mnt/downloads/dev/ai/control/.worktree/e4c20fb-final-rd`.
Evidence namespace: `.tmp/release-build-e4c20fb-20261124`.

Release session `281474976710663` ran `:app:lintRelease :app:assembleRelease`
with the established toolchain, runtime bundles and ordinary incremental
checks. It passed in 7m 51s, exit 0, with zero lint errors and 150 warnings.
Before overwriting release outputs, 20 files totaling 59,548,776 bytes were
archived and verified against retained 107 outputs. The successful QA recovery
packet, actual QA models/JARs/classes, failed first attempt, and older signed
releases were hash-protected throughout this build and signing.

Signing/audit session `281474976710682` completed exit 0 at
20:33:11 UTC on 2026-11-24. The existing expected-certificate signing flow was
used without exporting private material. Producer preview labeling remains
intact in the raw producer receipt; the separate current production-package
audit passes its bounded checks. The signed source receipt records no publication.

The signed APK is retained only on RD at
`.tmp/release-build-e4c20fb-20261124/artifacts/control-arm64-v8a.apk`:
34,490,539 bytes, SHA-256
`7243010c02afa6b52d95ebb3fcfb4e38b76f5f7ed248c67db2075e38e62ba11c`.
Its public certificate SHA-256 is
`7ec1120aabe42899d857c04fe90e24d4586cf3c4201b8a05b5dbcfb4ce49ffea`.
Package `app.smallthingz.control`, version 36 / `0.1.0`, arm64-v8a only;
debuggable, test-only and shell-profileable are false. Bootstrap credential
assets are absent. Signature, manifest and 16 KiB packaging/alignment audits
all pass. This is not deployment or runtime/production readiness acceptance.

Unsigned APK: 34,471,668 bytes, SHA-256
`5dd1f880404d60919e604a611efd2f01efcd877913f45e8026e3aab16e8df7a1`.
All 121 original ZIP payload entries are unchanged; exactly three V1 signature
entries were added. Signed DEX contains release R8 map ID
`5c501a57ecb34a689e574589141044aedfe196fc5bc3e90ed0821fb8e5abdcdf`.
Raw map SHA is `765d2f16006700d5bbf4dc42b9ee20c737eb851520b37dd8096a045313c6dbae`;
lossless gzip SHA is `1a5edad7c700636ed55eae3a9a837ca0fe266dc6ff2757ec448d7fdfd9ac3f37`.
Raw app configuration SHA is
`ccbe79149811ad8e6071f562e1fa417124dd59cd798c3bca71f0b83e329bc1eb`;
gzip SHA is `1ec64d40ccd333889f221a3760c42fa59e1183f8414133e5acfe2513889131c8`.

All 1,646 Control and 924 library source hashes remain unchanged. Before/after
source inventory SHA is
`b3f6d47212e9adb8b6800fac11b518a4c5d894408ad6e9a033a7dce2ee7394a4`.
The 68-file release capture manifest hashes to
`81bff9e2e8a8561d72ee6d2931119bcc7a2fc234014fd0bc171d96d91d3b8f12`;
the signed source receipt hashes to
`2e28e98121e8df9cc55fdc986ae2c1fd4a0336afd6895406da62ce0c7157257e`.

These 11 public receipts preserve exact RD bytes, checked by
`public-receipts-manifest.json`. Only 90,353 bytes of public metadata were
transferred; no APK, mapping payload or private signing material was copied
to cloud. The original e4 daemon failure and successful QA recovery remain
separate records. No additional JVM or library self-target runtime test was run.

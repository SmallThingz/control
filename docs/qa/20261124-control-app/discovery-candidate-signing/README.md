# Discovery candidate 0948: production signing qualification

The existing production signer signed the completed Control
`0948e62a0f6edccc3f3e08d0c52c616c10986b26` release, built with library
`b264272fba049b51ff157d997f3599c96a60fcba`. The returned cloud artifact passes
the current production release audit: package `app.smallthingz.control`, version
`0.1.0` / code **36**, **arm64-v8a only**, non-debuggable, non-test-only,
non-profileable, no bootstrap credential assets, current native/Python payloads,
and 16 KiB ELF/ZIP alignment. Nothing was installed or published.

| Artifact | SHA-256 | Bytes |
| --- | --- | ---: |
| Unsigned release | `b1acdf1b583dd67536c2183358dbc37e8c32c77fcd04e4576589907e8c232c9d` | 34,456,184 |
| Signed production candidate | `c2f6adc15cac0337c07772d596d799963d720340e9a5ba69be33f01fabe45414` | 34,474,155 |
| Public signature delta | `420ef3cec481da064b61f573e8773f5aef5d08bac93c0513acce619d11b68fd2` | 16,330 |

Certificate SHA-256 is
`7ec1120aabe42899d857c04fe90e24d4586cf3c4201b8a05b5dbcfb4ce49ffea`.
The signer is the existing RD Control key, selected with an exact expected
certificate; no key creation, replacement, export or transfer occurred. This
custody statement describes the observed workflow, not something a signature
alone proves.

The build receipt records exit 0 and unchanged source. All **536 captured inputs**
independently match the exact build commit. Archived JVM XML independently totals
**553 tests in 82 suites**, zero failures/errors/skips; **466 main/JVM input
hashes** match between that unit run and the combined build. Archived QA lint
contains **151 warnings**, no errors. The archived QA model declares shrinking;
the release R8 map decodes to 18,570,067 bytes with SHA-256
`06b36ce190842d2c1d46a84d5405a57feb1254fd8ac8e7b31889890e1939ee1d`.
This follow-up did not build or rerun JVM/Android tests.

Signing used fresh RD staging
`.tmp/control-cloud-release-discovery-0948-20261124.zqkJxK` under the existing
Control checkout. Native `rd/exchange` copied the unsigned APK with a matching
hash and exported the signed immutable snapshot. That export returned a
temporary attachment URI, not a cloud filesystem file. The existing bsdiff4
transfer workflow then supplied the public signature delta; independent cloud
replay matched the full RD signed hash before auditing. No credential or key
material is in the delta.

There was **one signing invocation**. Its wrapper exited 1 after signing because
an overstrict ZIP equality check rejected the three newly added `META-INF`
signature entries. The initial failure and exact recipe remain archived.
Read-only verification of the existing output passed: every one of the **121
original ZIP entries** has identical content, and the only additions are
`MANIFEST.MF`, `RC-PREVI.RSA` and `RC-PREVI.SF` under `META-INF/`. Signing was
not repeated. The `.py.txt` files are historical executed recipes, not an
instruction to rerun the failed wrapper.

The delta, full audit and operational receipts remain in
`.tmp/control-discovery-candidate/production-signing-0948/`, with release mapping
in its parent. The coordinator later removed the two duplicate cloud release
APKs only after rehashing identical retained RD copies. The
[relocation receipt](artifact-relocation.json) records both full hashes, sizes,
old cloud paths and current RD paths under
`/mnt/downloads/dev/ai/control/.tmp/control-cloud-release-discovery-0948-20261124.zqkJxK/`:
`release-unsigned.apk` and `control-release.apk`. They are retained, not lost.
This archive preserves the coordinator's verification receipt and performs no
new RD access, deletion or binary transfer.

The coordinator subsequently transferred and verified unsigned QA `1be30bcd…`
(34,531,926 bytes), then removed that exact local duplicate. Its retained RD copy is
`/mnt/downloads/dev/ai/control/.tmp/control-cloud-archive-20261124-plugin-build/discovery-0948-uiqa-unsigned.apk`,
with `transfer_verified=true` in the supplied receipt. The receipt's original
scope text still says "two" while that earlier snapshot's artifact list has
three entries; both are preserved unchanged.

The [latest four-artifact receipt](artifact-relocation-fourth.json) supersedes
that earlier count and corrects the scope wording. It also records old b264
production `e0b94b3f9ee72ca30aebba70f4f2f6ac2fb7ef2a88f9359935aa74afd2ed0a08`,
**34,474,155 bytes**, retained and independently rehashed by root at
`/mnt/downloads/dev/ai/control/.tmp/control-cloud-release-b264-20261124/control-release.apk`
before its exact cloud duplicate was removed. **All four APKs are retained on
RD, not lost.** This archive records root's receipts without new RD access.

Given the retained unsigned APK and public delta,
`bsdiff4.patch(unsigned_bytes, delta_bytes)` reproduces the exact signed APK.
Verify both input hashes above before replay, create a new output without
overwriting, and require the signed hash above afterward. This is byte replay,
not a claim that another signing invocation is deterministic.

The cloud audit command was:

```sh
JAVA_HOME=/workspace/android-toolchain/jdk \
PATH=/workspace/android-toolchain/jdk/bin:$PATH \
python3 -B scripts/release-audit.py \
  .tmp/control-discovery-candidate/production-signing-0948/control-release.apk \
  --sdk /workspace/android-toolchain/sdk --production \
  --expected-certificate 7ec1120aabe42899d857c04fe90e24d4586cf3c4201b8a05b5dbcfb4ce49ffea \
  --package app.smallthingz.control --version 0.1.0 --minimum-version-code 36 \
  --current-control --expected-abi control-release.apk=arm64-v8a \
  --mapping .tmp/control-discovery-candidate/release-mapping.txt.gz \
  --output .tmp/control-discovery-candidate/production-signing-0948/release-audit.json
```

The audit result was also checked for exact version code 36 and
`shell_profileable: false`. [verification.json](verification.json) records the
derived checks and artifact bindings. [manifest.json](manifest.json) binds the
15 preserved receipts to their original and archived bytes; gzip members decode
to the exact source files. APKs, signature deltas, private signing material and
credentials are not committed here. This packet makes no runtime, production
deployment, recovery, ingress or performance claim.

# Final 107 QA: public signing, audit and transfer evidence

The supplied receipts record successful signing and packaging audit of new QA
**`090166fa97d7ee13b2a8c724ed3e2faa37e99625f55845d52bea5a277e09705a`**,
**34,564,441 bytes**, for app source **`10707630765ddbe92544a5a4858d6809295f4015`**
and library **`e17bec64e38a2d4f1758f993dc1199a57b321a1a`**.
Both recorded commands exit **0**. **No installation, Android Runtime (ART)
execution, fresh-onboarding fix pass or production readiness is established.**
The signing receipt explicitly retains `installed:false` and
`production_ready:false`; this archive makes no live device-state assertion.

## Exact artifact and signer

| Field | Retained value |
| --- | --- |
| Package / version | `app.smallthingz.control.uiqa.cloud` / 36 / `0.1.0-uiqa.cloud` |
| Signed APK SHA-256 | `090166fa97d7ee13b2a8c724ed3e2faa37e99625f55845d52bea5a277e09705a` |
| Unsigned APK SHA-256 | `d9bde0dafa3b12f2f98dad1e1a76f822096eba5d85a5556b02465641d49e1496` |
| Unsigned APK bytes | 34,547,178 |
| QA certificate SHA-256 | `52e99e059ac6720c9e09ff33766dca5eb90d97cead0ffa3566c60f18c7d01654` |
| Signing verification time | **2026-11-24 19:04:48.932188 UTC** |

[Signing request](signing-request.json), [signing exit](signing-exit.json) and
[signing receipt](signing-receipt.json) bind source, unsigned/signed identities
and signer. [Signer verification](signer-verification.txt) reports **one signer,
v3 verified**; other listed signature schemes and SourceStamp are false.
The public certificate subject is `C=US, O=Android, CN=Android Debug`.
It is the QA signer, not the production-package release signer.

The signing receipt records unchanged original payload entries, three added
v1-signature entries and a successful 16 KiB zipalign check. Added v1 entries
do not override the separate verifier's **v1 verification false** result.
The empty [zipalign output](zipalign-verification.txt) and
[signing log](signing.log) are preserved; their emptiness alone establishes no
pass. Payload equality/zipalign are retained signing assertions, not checks
rerun by the archivist.

[App audit](app-audit.json) records **pass**, preview mode, with
[audit exit 0](app-audit-exit.json) and an empty [audit log](app-audit.log).
It records non-debuggable, non-test-only, **shell-profileable** QA packaging,
no bootstrap credential assets, **15 arm64-only native libraries** with 16 KiB
load-segment alignment, and the embedded Python/pinned tunnel payload.
This bounded packaging result is not a production release or runtime result.

## Transfer and preserved rejection records

[Transfer receipt](transfer-receipt.json), verified by the coordinator at
**19:04:35.686166 UTC**, binds the RD unsigned APK path, byte total/hash and
**66 sequential chunk receipts**: 65 × 524,288 bytes plus 468,458 bytes.

[Attempt 1](transfer-attempt1.json) retains the rejected 1 MiB read,
`file_written:false`, `apk_acceptance:false`, cause **unclassified**.
The successful transfer receipt separately records an initial chunk-5
completeness-guard rejection, with no artifact acceptance. Its raw failed
response is not supplied here. Later complete reads do not erase either
rejection or classify its cause. The receipt's prior generated-chunk cleanup
is historical; this archive deleted nothing.

The archivist rehashed only the two new local APKs and matched their exact
sizes/hashes to the signing/audit/transfer receipts. All **66** base64 chunk
hashes also reproduce from the local unsigned APK using one terminal LF byte.
An initial archive-review comparison assumed no LF and failed; the exact
encoding and correction are disclosed in [verification](verification.json).
No artifact or original receipt was changed, and this encoding assumption is
not an additional APK/runtime failure.

## Build boundary: final packet still pending

[Start provenance](provenance-start.json) records the app/library freeze,
**924** library source entries, **1,475** captured source files and the original
**18:41:53.854960 UTC** start. Its `signing_requested:false` describes that
earlier checkpoint; the later signing receipts remain separate.
The single source-pin blob matches its recorded hash and library revision;
this archive did **not** repeat the 1,475-file source inventory check.

[Coordinator build status](coordinator-build-status.json) records the supplied
**QA-stage pass in 8m 49s**, **621 app JVM tests / zero failures** and
**561 library JVM tests / zero failures**. These counts/duration are explicitly
coordinator-reported: the underlying terminal build log, JUnit XML and final
producer packet have not been supplied in this directory, so no independent
suite/error/skip count or final build-completion assertion is added.
**Pascal's library Android-test build is still ongoing at that checkpoint**;
the final packet remains pending. No ART or library device-test result follows.

The [original 67361ac/439 fresh-onboarding failure](../final-673-new-install-onboarding/README.md)
and earlier bounded passes retain their original artifacts and installation
epochs. UID 10716/task 8818 are historical observations, not guards for a later
install/run. A new signed QA artifact alone does not resolve that blocking UI
failure or close IME, performance, active recovery or acceptance gates.

[Manifest](manifest.json) binds **12 byte-exact public originals** plus authored
status/verification and this narrative. Only this new packet was checked.
No APK, idsig, signing script, private key/password, credential, screenshot or
unrelated staging file is committed. No phone action, build, signer/auditor
execution or historical hash sweep occurred during archiving.

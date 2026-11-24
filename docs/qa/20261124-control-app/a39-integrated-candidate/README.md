# Integrated a39 candidate: artifact and runtime evidence

App runtime inputs are equivalent to Control `293fc6fe2ab065c50012f480aaf5878354f211a4`,
pinning library `a39b436bb5ab34466349ba35d8658ee02ac7310e`. Later changes through
`15feff4` concern test code, runner packaging and documentation. This evidence
does not qualify the subsequent `52e6d4f` library integration.

| Artifact | SHA-256 |
| --- | --- |
| Signed minified QA app | `c7aa1a42b91d02de4afd03102fd1d372ce3ec65ee429cdf8dcb1a5cf8a30b1bc` |
| Private test APK, source `f46c2e7` | `2db3668a52b7ea579f24dd5bda2989f8134968cf1a7eab63bfb773c83a3584bc` |
| Physical test APK, source `15feff4` | `2bade0c20c54aeafcfa6dd7fc1a50977456f964826b2510910e3f26e7b06cb6f` |
| Signed production candidate, not installed | `84d84c709c28dc12456e8340779e7e9ba49a9f51f6147def6d20cf7f870e246d` |

Both app packaging audits pass, including package/version, signer, payload,
non-debuggable status and 16 KiB alignment. The coordinator ran production
signing on RD in `.tmp/control-cloud-release-a39-20261124`, then reconstructed
the signed public APK in cloud from a verified public binary delta. The
[RD public receipt](rd-public-signing-receipt.json) binds both APK hashes, delta
and public certificate. The assertion that private signing material stayed on
RD is the coordinator's execution provenance, not something an APK audit proves.
The app passes 549 JVM tests in 81 suites, zero failures/errors/skips; QA lint
reports zero errors and 151 warnings; release vital-lint tasks succeeded.
Both app/test pairs have zero missing shared types, fields or methods in the
symbolic ABI check; its documented platform exceptions and limits remain.

Actual CM results:

- **Private startup smoke passed**, one test, 1.575 seconds, display263 released.
  This resolves the earlier shared Trace/Kotlin Lambda startup linkage failures.
  The post-capture contains an external primary IME request after cleanup; full
  keyboard isolation is not established by the endpoint samples.
- **Normal flow failed at Activity recreation.** Onboarding, Undo and Back
  discard assertions passed. The test runner rejected Android's already attached
  preserved window in `callActivityOnCreate`. Persistence/recreation checks did
  not finish. The process crashed, so no runner cleanup receipt exists. Subsequent
  system inspection found no QA Activity or display264. It is not a normal-flow
  pass and must be rerun after the harness repair with an explicit fixture state.
- **Physical keyboard smoke failed before the Settings click.** The actual app
  first became focused on display0, then lost focus during `reveal(settings)`.
  The guard stopped the operation. No keyboard binding/composition proof was
  obtained. Owned Activity cleanup and unchanged selected IME both passed.
  This run independently checks its prerequisites because normal qualification
  stopped at the preserved-window harness failure; it does not waive that failure.

Complete test streams, metadata reductions, build logs, JVM results and audits
are compressed alongside this file. `manifest.json` records original and stored
hashes. App source capture/result records preserve all 434 inputs; private and
physical test source manifests preserve their independently compiled snapshots.
Signed APKs and R8 maps remain in the owned `.tmp/control-a39-candidate`
and `.tmp/control-a39-physical` artifact directories. No production update,
whole-app performance pass, accessibility pass or production acceptance occurred.

Subsequent cleanup retired the two superseded failed QA app bodies, a39 unsigned
app bodies, and redundant/noncanonical tunnel build binaries. The exact paths,
hashes and sizes are retained in `obsolete-app-runtime-retirement.json.gz`.
Signed a39 QA/production artifacts, the signed production rollback, canonical
runtime bundles, source and failure receipts remain. Exact replay from the
retired local unsigned/failed binaries is no longer claimed.

# Audited ad9 candidate, not production acceptance

The aggregate build using Control `18d4256` and library `ad9bb92` succeeds:
549 JVM tests in 81 suites, zero failures/errors/skips, UI QA lint with zero
errors and 151 warnings, both minified QA APKs, and the minified release APK.
Release vital lint reports no errors or warnings. Subsequent source changes
during this build are QA metadata/documentation only.

The QA app passes its explicit package/version, matching signer, non-debuggable,
profileable, ARM64, current-product payload and 16 KiB packaging audit. Actual
device smoke fails before display allocation because AndroidX Test references
`androidx.tracing.Trace`, which target-app shrinking removed/inlined. The test
APK compilation pass was insufficient to catch this runtime dependency. The
failure, full aggregate log, lint and JVM records are preserved here. No normal
app-flow or performance pass follows from this candidate.

The release APK was transferred to the task-owned RD staging directory and
signed there with the existing production certificate. Only public signed APK
bytes were recovered to cloud using a verified 16,260-byte binary delta. The
private key and password were not copied. Local `release-audit.py --production
--current-control` passes, binding the full release APK, version/code, expected
certificate, exact ABI set, public runtime payloads and R8 mapping. The signed
APK is retained at `.tmp/control-release-ad9/control-release.apk`.

Reverb's architecture review subsequently identified two browser lifecycle
counterexamples requiring corrections. That work and the QA-only tracing
retention fix supersede this candidate. No production installation, live
transport replacement, main-branch merge or public release was performed.

See `manifest.json`, `production-audit.json` and `uiqa-audit.json` for exact
identities. A successful audit proves those enumerated artifact properties;
it does not establish application correctness, update recovery or performance.

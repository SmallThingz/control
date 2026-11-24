# e4 RD QA attempt 1: failed, preserved

Exact app `e4c20fbc9f47c9e24ac130fb42bb85cf97798ed9`, NativeUI
`e17bec64e38a2d4f1758f993dc1199a57b321a1a`, owned RD tree
`/mnt/downloads/dev/ai/control/.worktree/e4c20fb-final-rd`.
Original build session: `281474976711234`.

JVM completed with 636 app tests and 561 library tests, zero failures, errors
or skips. QA exited 1 at 20:06:07.445 UTC on 2026-11-24:
`Gradle build daemon disappeared unexpectedly (it may have been killed or may have crashed)`.
Assembly, tunnel APK verification and AndroidTest compilation appear in the
log, but the full QA command did not pass. Release remains blocked.

The exact named daemon log identifies PID 1165299 and this worktree/build ID.
After explicitly excluding protected PID 21768, the named daemon's process
path was absent. Neither log names a JVM crash file or contains a fatal/OOM
diagnostic. Cgroup `memory.events` had cumulative `oom_kill=5`; without a
before-build baseline this does not establish causation. The cause remains
unclassified. No broad process/kernel scan, cancellation or retry occurred.

Post-failure verification confirms all 1,646 app and 924 library source hashes
unchanged and a clean exact Git HEAD. Source inventory before/after SHA-256:
`b3f6d47212e9adb8b6800fac11b518a4c5d894408ad6e9a033a7dce2ee7394a4`.

The failed attempt's evidence directory is
`.tmp/qa-build-e4c20fb-20261124` under that RD tree. Its separate `failure-packet`
retains 219 files (3,085,562 bytes), including original logs, compressed mapping
and app configuration, four app models, an archive of 46 test model/class
files, source inventories and all completed JUnit XMLs. It is not a successful
build packet. Raw receipts are preserved without schema normalization.

The 34,547,602-byte unsigned APK, SHA-256
`682d85334e5d0caf58b237028896f1fbd805cd67915c1761f5d2e9097a038341`,
is retained with a separate inode at `failure-artifacts/app-uiQa-unsigned.apk`
inside the evidence directory. It remains unqualified; partial transfer is
not signing, installation or acceptance.

The six small public receipts here preserve exact RD bytes and are verified
by `public-receipts-manifest.json`. `capture-summary.json` separately records
the raw failure packet, mapping/configuration hashes and snapshot binding.
No APK, JAR or mapping payload was copied into this documentation.

Proposed recovery, not started: repeat only the five QA tasks and unchanged
options in `qa-result.json`, using a new
`.tmp/qa-build-e4c20fb-20261124-recovery1` evidence namespace. Retain the passed
JVM result; do not rerun JVM tests or rewrite this failed attempt. Release
requires a successful QA result and immutable same-run artifact capture.

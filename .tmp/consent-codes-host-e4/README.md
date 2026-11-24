# Consent request-code JVM validation

**The five actual `PhoneProviderConsentRequestCodesTest` JUnit cases passed**:
`OK (5 tests)`, process exit 0. This closes the pure-helper JUnit execution gap
recorded in P3 commit `43c036389a82d353507c0217a3513a6ea2e6a9fc`.

The separate negative control ran **one case only**,
`settingsLaunch9217PassesTheApprovalFirstResultGate`. A receipt-only helper copy
restored the original Settings prefix `0x4000`, preserving the other expressions.
It produced `0x6400`, reported `approvalOwns=true`, and failed the unchanged test
with `expected:<41984> but was:<25600>` (JUnit 1 failure, process exit 1).
This expected original-collision failure remains preserved, not relabeled a pass.
The original constants and owner-source hashes were read from `78c31a7…`; this
is a reconstruction of the old pure allocation rule, not an original APK run.

Execution used only the existing Kotlin compiler `2.4.21`, JUnit `4.13.2`, cached
dependencies and `/workspace/android-toolchain/jdk/bin/java`. The reference was
Kuhn's `discovery-host-empty/run.py`; its timeout was omitted. No Gradle, download,
CM/RD action, CPU limit, process timeout, retry, broad suite or IME rerun occurred.
The positive compile included only the exact helper and exact test. The negative
compile added a tiny single-method JUnit launcher. Android Activity owners and
the full application remain subject to coordinated build/runtime qualification.

Executed command from `/workspace/control`:

```sh
python3 -B .tmp/consent-codes-host-e4/run.py
```

The runner retains each exact JVM argv/cwd, stdout, stderr, exit and hashes in
`*.command.json`, `*.stdout.log`, `*.stderr.log`, and `*.result.json`.
[results.json](results.json) binds reviewed inputs, toolchain binaries, command
records, negative-control derivation and every generated class/log artifact.
All recorded artifact hashes were reverified. Source files remained unchanged.
The raw JUnit stdout retains its terminal blank line: `git diff --check` flags
that log only. It was preserved byte-for-byte; non-log files pass the check.
The packet is about 70 KiB; compiled classes remain local and are not committed.
New directories are 0700 and files are exclusive0600. Existing outputs must not
be overwritten; this completed directory is evidence, not a reusable run slot.

SHA-256:

- Helper: `7e337852147e0e981e4fd4fc2f42ef2aac226d7e259063c074b9db832fe8803a`
- Actual test: `c80ddcc7924e1f990dbd14b30ed158058baacf2401e4ceabfc341915b572d897`
- Harness: `18db6df51ea095cf46c6ced06199669fd6c7c50d726e3098f117351d2fa1dbc1`
- Results: `0c79f9c1d089bfe9e790aeb1c0c48817db57ff4cff9fc2a79f5c670d2e275110`

# Physical v8: successful build, mixed non-UI device result

The v8 observer builds successfully, and its actual non-UI contract suite on
final QA **`43960d59…`** passes **11 JUnit tests**. **Overall collector
`passed=false` is preserved:** `primary_samples_equal=false`. This is a partial,
unaccepted device qualification, not an overall pass or evidence of an app
execution failure. **No cause is assigned** to the primary-sample mismatch.

## Exact observer build and binding

[source-before.json.gz](source-before.json.gz) records source
**`3c81366aded68f7e79932c47a6b25445f1391db1`**, the existing final439 app and B264
library. All **543** captured input hashes independently match that Git commit.
[build-result.json](build-result.json) reports exit **0**,
`source_unchanged=true`, completed **17:51:39.485629 UTC**;
[build.log.gz](build.log.gz) records **2m 42s**.

Signed observer SHA-256
**`bf76b282748ace5f28b88cd596ad5b751209fe932db77121308736d45a6561cb`**,
**832,289 bytes**, matches the actual retained APK and
[artifact-identity.json](artifact-identity.json). The raw unsigned hash is retained
as reported, not independently rehashed from live build output.
[signer-verification.txt](signer-verification.txt) records v3 verification with
the matching QA certificate **`52e99e05…`**. Signing was not rerun.

The source change from `46ebcec` affects only
`ControlPhysicalFloatingContractTest.java` and `ControlPhysicalRunner.java` in
`app/src/androidTest`. The main app tree equals frozen `67361ac`; this observer
assembly is not a new installed-app result.
[final439-abi.json](final439-abi.json) binds exact final439 and bf76 hashes, with
zero missing types/methods/fields and **five hidden SDK methods unverified**.
It is a symbolic presence check, not access/invocation/reflection/runtime proof.

[build-verification.json](build-verification.json) records these checks.
[local-artifacts.json](local-artifacts.json) fingerprints the retained APK,
idsig, R8 mapping/configuration/seeds/usage and compiled-model archive; those
payloads stay under `.tmp/control-common-physical-floating-v8` and are not copied
into Git. No compiler, signer or ABI analyzer was executed during archiving.

## Actual non-UI contract result: keep both outcomes

[contract-v8-stdout.txt.gz](contract-v8-stdout.txt.gz) is the exact **11,588-byte**
raw stream, SHA-256
`38cade2be243d9f475d38cbb93fc3002838f6605eebcc932ba393bfd036548d4`.
It reports **11 individual JUnit passes**, **0.109 s**, framework terminal code
**-1**. The [collector summary](contract-v8-summary.json) records process exit
**0**, **9/10 checks true**, but **`passed:false`** because the primary endpoint
comparison is false. Process/JUnit success does not override that result.

The raw stream binds final app
`43960d5946cdb8fbf075b6f62ca3d0ebb3fa34d2e2a61f1dce95595416243628`,
observer bf76 above, matching QA certificate and UID **10709**. The operator
source label **`67361ac`** denotes app source; observer build source is `3c81366`.
Only one numbered phase occurs: **`physical_artifacts_verified`**. It reports:

- **0 owned Activities**, **0 rejected creations**, owned task **-1**;
- `physical_cleanup_complete=true` and
  `physical_launch_contract_complete=true`;
- selected IME unchanged.

No armed-launch phase occurs, and no app Activity, editor, visibility,
keyboard-origin composition or performance workload is evidenced by this suite. Test names
referring to create/reveal are contract-model cases, not evidence that those
app-window actions occurred. The elapsed JUnit time is not a benchmark.

Six checks reproduce from the raw stream: 11 JUnit passes, no failure marker,
cleanup, launch-contract completion, no owned Activities and no rejected
creations. Four checks are collector-reported comparisons whose raw before/after
snapshots are not supplied here: **QA files equal**, **primary samples unequal**,
**production samples equal** and **listener samples equal**. They are preserved
without claiming independent recomputation or continuous isolation.

[run-v8-contract.py.txt](run-v8-contract.py.txt) retains the exact inert source.
Its primary comparison consists of a combined focus fingerprint and
`input_shown` boolean. Without the underlying samples, this archive cannot say
which component differed or why. It does not attribute the mismatch to the
user, app, OEM, IME, instrumentation or later device state.

## Later preflight and prospective binder are separate

The coordinator subsequently reports a read-only observation of **portrait
rotation 0 with the IME shown** and actual foreground use. Visible interactions
are held for that actual use. **No v8 IME or performance run has started.** This
later observation does not establish the cause of the earlier primary mismatch;
no unrelated foreground identity or raw preflight dump is committed.

The prospective **`common-v8-01`** binder is bound to rotation **1**, not an
executed workload. Root will supersede it with fresh qualified geometry rather
than rotating the phone. The contract raw stream's rotation-1 reference
(`external-floating-fresh-v3`, fixture SHA `7c5b97a3…`) does not establish that a
later portrait surface matches that prospective binder or that a visible launch
has been admitted.

[device-verification.json](device-verification.json) preserves phase/test
checks, the exact mixed result and the coordinator-attributed later observation.
The original operator envelope is fingerprinted and verified to contain the
same summary and raw bytes; it remains local without duplicate Git payload.
[manifest.json](manifest.json) binds original and stored hashes.

The [three private-v6 passes](../final-673-private-v6/README.md) are separate
functional evidence. They do not convert this mixed physical-contract result
into device, IME, recovery, performance or overall production acceptance.

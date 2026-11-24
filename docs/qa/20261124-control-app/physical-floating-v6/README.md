# Physical floating v6: strict-reference non-UI contract qualification

The actual Android run reports **OK (11 tests)** in **0.041 seconds**, with all
**nine recorded checks passing**, zero owned Activities and zero rejected
creations. Separately, a fresh offline cloud rerun passes **98 Python tests**.
Neither result qualifies actual floating placement, app-window visibility,
starting-preview fit, keyboard-origin input, app UI acceptance or performance.

## Build, source and signature

Observer source is **`40026341254ecc67141203a7efc0407cdaa5ab94`**. All **537 input
hashes** in [source-before.json.gz](source-before.json.gz) independently match
that commit. [build-result.json](build-result.json) records exit 0, unchanged
source and completion at **2026-11-24 15:54:59 UTC**;
[build.log.gz](build.log.gz) records **BUILD SUCCESSFUL in 53s**.

Signed observer [identity](artifact-identity.json):
`6f6a6f80198a9eb83a82e72f3909657b5c0e429c5628faa3c65fa4eea1fe6fa5`,
**824,097 bytes**. The recorded raw build-APK hash is `398d0574…`; archive work
independently rehashed the retained signed APK, not the raw build APK.
[signer-verification.txt](signer-verification.txt) records a verified v3 signature
with certificate `52e99e059ac6720c9e09ff33766dca5eb90d97cead0ffa3566c60f18c7d01654`.
A separate read-only verification of the retained signed APK also passed.

The device target remains discovery QA **`9beca481…`**, app build source
`0948e62a0f6edccc3f3e08d0c52c616c10986b26`, library
`b264272fba049b51ff157d997f3599c96a60fcba`. Observer source and app build source
remain distinct. No app rebuild was performed for this archive.

## Exact Android invocation and evidence

[device-receipts.json](device-receipts.json) preserves all **nine original phone
JSON objects**, including exact install and `/system/bin/am instrument -w -r
--user 0` argv. The command has no `--no-restart` option and selects:

```text
runner: app.smallthingz.control.uiqa.cloud.test/dev.aicore.app.phone.qa.ControlPhysicalRunner
class: dev.aicore.app.phone.qa.ControlPhysicalFloatingContractTest
controlqa_mode: floating-contract
controlqa_contract: control-physical-floating-contract-v2
controlqa_floating.version: external-floating-fresh-v2
```

The invocation binds the **portrait** historical reference: **1220 × 1952
logical px, density 464, rotation 0, display 0**. Its full nonce, reference hash,
artifact hashes and revision arguments are retained. The historical mini-window
rectangle in `reference-source.json` is not a normal-window scale preference
or current visual evidence. No actual launch rendezvous occurred.

Source v2 accepts only the exact saved portrait tuple above or the saved
**1220 × 1830 / 464 dpi / rotation 3 / display 0** landscape tuple. One tuple is
bound before a run; the runner does not switch references after admission.
The non-UI tests exercise both tuples and cross-tuple rejection. That parser
coverage does not establish either tuple's rendered geometry on the phone.

[device-contract-stdout.txt.gz](device-contract-stdout.txt.gz) losslessly retains
**11,588 bytes**, decoded SHA-256
`f218e92a555c262011a7abc15fee6203e3eacc3bedcab881f89c7824f25b37f0`.
[device-contract-summary.json](device-contract-summary.json) is unchanged.
Independent parsing confirms eleven distinct successful JUnit test records,
no negative test status, and terminal `INSTRUMENTATION_CODE: -1`.

All nine summary checks reproduce from the raw output and full phone receipts.
The runner reports cleanup and launch-contract completion with zero owned
Activities and zero rejected creations. Before/after samples preserve all five
captured QA preference files, production process identity and selected IME/focus
fingerprints across **2.212 seconds**. These are point observations, not
continuous primary isolation or service recovery. Zero-window cleanup does not
qualify cleanup of an actual floating Activity.

[run-floating-contract-v6.py.txt](run-floating-contract-v6.py.txt) is the exact
supplied public phone collector, retained without execution by this archive.
Its imported `qa_recovery.py` hash in [verification.json](verification.json) was
measured during archive work; it is not a pre-run device-byte attestation.

## Separate offline Python evidence

[host-tests.txt](host-tests.txt) records a fresh **98-test** cloud Python pass in
**16.807 seconds**, distinct from the coordinator's earlier reported host run
and the 11 Android tests. [host-tests.json](host-tests.json) records exact argv,
Python version, execution times, exit code, output hash and source hashes.
All performance-directory Python sources matched `4002634` before this rerun:

```sh
python -B -m unittest discover -s docs/qa/20261124-control-app/performance -p 'test_*.py' -v
```

These are offline synthetic receipt/reducer tests. They perform no device
qualification and establish no phone performance result.

## ABI and local compiled evidence

[candidate-abi.json](candidate-abi.json) pairs this exact observer with QA
`9beca481…`, reporting zero missing types/methods/fields and **five hidden
framework methods unverified**. Its scope is symbolic DEX presence with
superclass/interface lookup; access, invocation kind, reflection and execution
remain outside it. No v6 baseline ABI or baseline device result is supplied.

The [generator inventory](shared-abi-generated/inputs.json),
[rules](shared-abi-generated/rules.pro), [TraceReferences rules](shared-abi-generated/trace.pro)
and [diagnostics](shared-abi-generated/trace.log) retain the **75-type** boundary.
Archive checks match all **40 named classfiles** and **four dependency models**
to the compiled archive; eight XML model hashes/attributes are retained in
[verification.json](verification.json), including shrinking declarations.

[local-artifacts.json](local-artifacts.json) binds the APK/idsig, R8 outputs and
[compiled archive](../../../../.tmp/control-common-physical-floating-v6/compiled-models.tar.gz).
The latter contains **57 entries / 48 regular files**, **138,482 bytes**, SHA-256
`df8a76c212df590fbc5f77f5e5ff50f2b12576b111c81cc59e34edb79e25b2fe`.
APKs, compiled archive and R8 mapping/configuration/seeds/usage remain local.

## Integrity and current qualification boundary

[manifest.json](manifest.json) binds every copied original to its source and
archived bytes, plus the authored README, verification and fresh host-run
receipts. Gzip members decode to their exact original bytes; originals are
unchanged. The manifest excludes itself.

The coordinator reports a public bounds-helper probe pass, with no visible QA
launch yet. Actual visible qualification is deferred by the current focus
conflict and lack of unobstructed placement space. This is a specific launch
precondition, **not a device-wide idle requirement**; background private-display
checks can continue. No bounds-helper receipt or visual-launch proof is added
by this bundle. The earlier [private-v4 failure](../discovery-normal-resume-attempt1/README.md)
remains unresolved, and [v5's contract pass](../physical-floating-v5/README.md)
remains historical. This archive performed no build, phone action or Android
test rerun.

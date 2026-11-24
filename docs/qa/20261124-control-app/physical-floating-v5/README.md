# Physical floating v5: non-UI contract qualification

The actual phone run reports **OK (11 tests)** in **0.089 seconds**, with all
**nine recorded checks passing**. This qualifies the fixed non-UI contract
selection only. It launches **zero app Activities** and establishes no floating
window fit, starting-preview fit, app functional acceptance, keyboard-origin
input, performance or production readiness.

## Exact build and artifact

- Observer build source: `f39799bce2022b13df41c26b331b8efe1dc02ca3`.
  All **537 captured input hashes** in [source-before.json.gz](source-before.json.gz)
  independently match that commit. [build-result.json](build-result.json) records
  exit 0 and unchanged source, finishing **2026-11-24 15:44:00 UTC**;
  [build.log.gz](build.log.gz) records **BUILD SUCCESSFUL in 2m 28s**.
- Signed observer: `0013673687fffcf5251fa5b6f52b7934fdfc9a5223269009a14272278da0aa1d`,
  **820,001 bytes**. [artifact-identity.json](artifact-identity.json) also retains
  the recorded raw build-APK hash `d85da8df…`. The signed APK was independently
  rehashed during archive work; the raw build APK was not independently rechecked.
- [signer-verification.txt](signer-verification.txt) records a verified v3
  signature with certificate
  `52e99e059ac6720c9e09ff33766dca5eb90d97cead0ffa3566c60f18c7d01654`.
  A separate read-only verification of the retained signed APK confirmed it.
- Device target: existing discovery QA app `9beca481…`, app build source
  `0948e62a0f6edccc3f3e08d0c52c616c10986b26`, library
  `b264272fba049b51ff157d997f3599c96a60fcba`. The observer source revision is
  distinct from the app build revision. Later private-runner diagnostics at
  `ce6206d` are not the source of this physical-v5 artifact.

## Device selection and retained records

The exact `pm install` and `/system/bin/am instrument -w -r --user 0` argv are
inside [device-receipts.json](device-receipts.json), which preserves all **nine
phone JSON objects**. The invocation has no `--no-restart` option. It selects:

```text
runner: app.smallthingz.control.uiqa.cloud.test/dev.aicore.app.phone.qa.ControlPhysicalRunner
class: dev.aicore.app.phone.qa.ControlPhysicalFloatingContractTest
controlqa_mode: floating-contract
controlqa_contract: control-physical-floating-contract-v2
controlqa_floating.version: external-floating-fresh-v1
```

The full reference, ownership nonce, app/test hashes, revision arguments and
`disableAnalytics=true` remain in the original argv. The reference's 1220 × 1830
logical dimensions, density 464 and rotation 3 are **declared historical inputs**
for these synthetic contract checks. The historical visual rectangle is not
current geometry or visibility evidence; no launch rendezvous was exercised.

[device-contract-stdout.txt.gz](device-contract-stdout.txt.gz) decodes exactly to
**11,588 bytes**, SHA-256
`826c70c77bb36d19226516fba3ef2315f64727f3fe64b58ebb556c4b2f6791e0`.
[device-contract-summary.json](device-contract-summary.json) is unchanged.
Independent parsing confirms eleven distinct successful JUnit test records,
no negative test status, and terminal `INSTRUMENTATION_CODE: -1`.

The runner reports cleanup and launch-contract completion with zero owned
Activities and zero rejected creations. Before/after samples preserve the five
captured QA preference files, production process identity, and the selected
IME/focus fingerprints. The samples are **3.629 seconds** apart; the after
snapshot has no QA main process. These are point observations, with no continuous
primary-isolation, service-recovery or app-window cleanup claim. A zero-window
contract completion does not qualify cleanup of an actual floating Activity.

[run-floating-contract-v5.py.txt](run-floating-contract-v5.py.txt) is the exact
public phone collector/invocation source supplied by the coordinator, retained
as historical evidence, not executed by this archive work. It creates its owned
output directory, records the install and test argv, and derives the nine checks.
Its imported `qa_recovery.py` dependency hash is recorded in
[verification.json](verification.json) as measured during archive work; it is not
a pre-run attestation of device-executed dependency bytes.

## ABI, shrinking and local compiled evidence

[candidate-abi.json](candidate-abi.json) pairs this exact observer with QA
`9beca481…`; [baseline-abi.json](baseline-abi.json) pairs it with baseline
`eae025ec…`. Both report zero missing types, methods or fields. Each leaves
**five hidden framework methods unverified**. Their scope is symbolic DEX
presence with superclass/interface lookup; access, invocation kind, reflection
and execution are outside those checks. The baseline was not run by this device
contract invocation.

The [generator inventory](shared-abi-generated/inputs.json),
[rules](shared-abi-generated/rules.pro), [TraceReferences rules](shared-abi-generated/trace.pro)
and [diagnostics](shared-abi-generated/trace.log) preserve the **75-type** boundary
and accepted non-runtime diagnostic limitations. The local compiled archive
independently matches all **40 named classfiles** and **four dependency models**.
Its eight XML models and their hashes/attributes are inventoried in
[verification.json](verification.json); the variant models report shrinking.
This is archived model evidence, not a new whole-app dependency-closure audit.

[local-artifacts.json](local-artifacts.json) binds the retained APK/idsig,
mapping, configuration, seeds, usage and
[compiled archive](../../../../.tmp/control-common-physical-floating-v5/compiled-models.tar.gz).
The archive has **57 entries / 48 regular files**, **135,602 bytes**, SHA-256
`743492f6872539ecd18733f1217f2abcbc3a5c9edf27f5a8159b565c16aba749`.
The R8 mapping decodes to **1,442,837 bytes**, SHA-256
`7d0bdcad170e4e5c557a03e9abde48343061b992651d209693f0dc1d4c4cc60e`.
These artifacts remain local and are not copied into Git.

## Integrity and remaining qualification

[manifest.json](manifest.json) binds every archived original to its source and
stored bytes, including lossless gzip members. It hashes authored verification,
local-artifact inventory and README files, excluding itself. Original local
evidence remains unchanged. Absolute paths inside receipts are historical paths,
not promises that shared build outputs still contain those bytes.

The [earlier private-v4 failure](../discovery-normal-resume-attempt1/README.md)
remains unresolved. This contract pass does not repair or override it. Actual
floating placement before visibility, OEM starting surfaces, focus, IME behavior,
app workflows and paired performance still require their own evidence.
This archive performed no build, phone action or device test rerun.

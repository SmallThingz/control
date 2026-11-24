# Physical floating v7: non-UI and bounded IME passes

The observer build **passes in 3m 14s**, exit **0**, with unchanged source
**`7bab758f27b391598d775cc8bee8c25c12b58bca`**. All **543 captured input hashes**
independently match that commit. The signed test APK and its bounded symbolic
ABI pairing against installed app `9beca481…` are verified below.

The actual device receipts now establish **11 non-UI tests and one IME test
passing on old app `9beca481…`**. Independent parsing reproduces every original
summary check. The IME pass covers existing keyboard binding/visibility and
separate direct app `InputConnection` checks. **Keyboard-origin composition was
not exercised.** The delayed screenshot is not first-frame or Home-fit evidence.
The prior [v6 failed run](../physical-floating-v6-ime-attempt2/README.md) remains
preserved; this later run uses a changed test harness on the same old app.

| Run | JUnit result/time | Summary checks | Owned Activities/task |
| --- | --- | --- | --- |
| Non-UI contract | 11 passes / 0.083 s | 10/10 true | 0 / no task |
| Actual IME | 1 pass / 3.629 s | 9/9 true | 1 / task 8807 |

These are bounded functional results, not performance measurements, production
qualification, active recovery or execution of the new feature candidate.

## Exact device evidence and invocation

- [Contract raw stdout, gzip](device-contract-attempt1-stdout.txt.gz):
  **11,588 bytes**, SHA-256
  `8e5a7afe229092ce0a248f863bdb352b503a011628b7fc2af407376276fcdb57`.
  Its [eight-object receipt envelope](device-contract-attempt1-receipts.json)
  is retained byte-for-byte.
- [IME raw stdout, gzip](device-ime-attempt1-stdout.txt.gz): **26,444 bytes**,
  SHA-256 `474ec1944f39b4b9bde820c05fc9221d24e04c6dd7dd0f5621e2bf9b64407996`.
  Its [14-object receipt envelope](device-ime-attempt1-receipts.json) is
  explicitly derived: only `preflight.json.focus` is replaced by line count
  and a hash, excluding an unrelated foreground Window/Activity identifier.
  All other objects, including the original summary, are unchanged. The local
  original is **9,719 bytes**, SHA-256
  `e8a07345ae7492cb7b2265ce8ca6b6813a0906787dd765b12cf8ec3cf75b197e`.

The exact summaries retain these scopes:

> Non-UI contract suite only; cannot arm a launch, no Activity or first-frame claim.

> Actual physical floating IME attempt; external first-observed captures require separate inspection. No performance acceptance.

Both commands use `/system/bin/am instrument -w -r --user 0`, exactly nine
arguments, no `--no-restart`, the fixed landscape reference
**1220 × 1830 / 464 dpi / rotation 3 / display 0**, and runner
`app.smallthingz.control.uiqa.cloud.test/dev.aicore.app.phone.qa.ControlPhysicalRunner`.
Exact argv and hash/revision bindings remain in each envelope.

| Mode | Contract | Whole class in `dev.aicore.app.phone.qa` |
| --- | --- | --- |
| `floating-contract` | `control-physical-floating-contract-v2` | `ControlPhysicalFloatingContractTest` |
| `ime-smoke` | `control-physical-ime-v1` | `ControlPhysicalImeSmokeTest` |

The contract command's short source label `7bab758` resolves to the exact full
observer build revision; the IME command records that full revision directly.
Both successful test-install receipts report exit 0 and `Success`. The exact
supplied [contract collector](run-device-contract.py.txt) and
[IME collector](run-physical-ime-v7-attempt1.py.txt) retain the install command
`/system/bin/pm install -r /data/local/tmp/control-qa-active-recovery-20261124/control-physical-floating-v7-test.apk`.
Install argv is attributed to those sources, since the install JSON stores only
exit/stdout/stderr. These inert `.py.txt` files were not executed for the archive.

## Actual scope, lifecycle and cleanup

[device-verification.json](device-verification.json) records successful individual
JUnit methods, both terminal codes **-1**, summary reproduction and phase order.
The non-UI suite emits only `physical_artifacts_verified`, reports zero Activities
and rejected creations, and never arms a launch. It supplies no visible UI proof.

The IME run has **nine ordered phases** and one external helper launch into task
**8807**. Probe/launch nonce and fixture hash match the runner argument. At both
`pre_create` and `post_create`, recorded content is **1220 × 1830**, bounds
**[1020,80]–[2240,1910]**, density **464**, rotation **3**, display **0**, no PiP.
The pre-create observation reports multi-window false; post-create reports true.
Source review confirms exact geometry/display/flag checks before app creation
and initialized multi-window/PiP checks after creation, before reveal. The earlier
v6 transcript did not contain these actual operand values; its failure is not
retroactively rewritten from this later observation.

The binding phase identifies the **empty, focused Tunnel ID editor**
`rc_tunnel_chatgpt_id`, served by the existing IME with accepting-text/visibility
and window focus true. The direct protocol phase separately verifies composing
replacement, selection/commit/delete, NEXT focus, DONE hide and restoration of
the synthetic draft to empty. It explicitly records
`physical_real_ime_composition_exercised=false`. This is neither real provider
credential entry nor keyboard-origin composition.

Both runners report cleanup, unchanged selected IME and zero rejected creations.
IME QA-task inventories are empty before/after. All five QA preference-file
samples, QA identity, production identity and loopback-listener samples match
across **4.453 seconds** for contract and **9.920 seconds** for IME. Both endpoint
samples have no QA process/service. These are point observations, compatible
with an intervening test process; they are not continuous isolation or recovery.
Contract focus/IME fingerprints match. The IME envelope has only a preflight
focus sample, so it does not establish before/after primary-focus equality.

## Delayed captures are not first-frame evidence

`observations.json` records two asynchronous capture attempts. The one tagged
`physical_float_before_visible`, SHA-256
**`c3a870bf2f8fad9fdeacba7fe1598399c284e090256842080c913a14264c4587`**,
was reviewed by root as **delayed Settings Tunnel ID plus IME**, not Home or the
first visible frame. The tag names the trigger; the collector starts a thread
and calls `screencap` later. It does not synchronize capture with that frame.
**Do not use this image as first-frame, Home-fit or visual-scale acceptance.**

The other capture hash is `0f16154aab5e17806376893cd5046ceb9ca3745e3e216947e900326bacb3a000`;
no visual interpretation is asserted here. Both images and full system dumps
remain phone-only. Archive work did not retrieve, inspect or rehash image bytes.
The runner itself records `physical_visual_scale_independently_verified=false`
and no public numeric windowing-mode value; helper mode 5 is a launch request.
The separate [manual landscape fit](../manual-landscape-first-layout/README.md)
and its reference image `320bd0eb…` must not be substituted for this run's first frame.

## Completed source, build and signature evidence

[source-before.json.gz](source-before.json.gz) records start
**2026-11-24 16:43:00.309081 UTC**;
[build-result.json](build-result.json) records completion at
**16:46:15.100884 UTC**, exit 0 and `source_unchanged=true`.
[build.log.gz](build.log.gz) contains `:app:assembleUiQaAndroidTest` and
**BUILD SUCCESSFUL in 3m 14s**. No build or compiler was invoked for this archive.

[artifact-identity.json](artifact-identity.json) binds signed observer
**`2176278ef6f70b31a291cde4fc09e2c5439da5aae2b904548be32d6772307796`**,
**832,289 bytes**. Archive work independently rehashed the retained APK and
reverified its signature. [signer-verification.txt](signer-verification.txt)
records one v3 signer, certificate
**`52e99e059ac6720c9e09ff33766dca5eb90d97cead0ffa3566c60f18c7d01654`**.
The raw build-APK hash `7f7a2a62…` is preserved as recorded; that raw APK was not
independently rehashed.

## Exact old-app pairing and limits

[candidate-abi.json](candidate-abi.json) pairs the observer above with app
**`9beca4817e478905cc541a1e2905eee2cf16d45b8aff810d25f121223067b499`**
and reports **zero missing types, methods or fields**. It includes **five hidden
framework methods unverified**. The scope is symbolic DEX presence with
superclass/interface lookup; access, invocation kind, reflection and execution
remain outside the check.

The old app comes from source `0948e62a0f6edccc3f3e08d0c52c616c10986b26`,
library `b264272fba049b51ff157d997f3599c96a60fcba`. It remains distinct from the
new feature code and this observer's build source. No new app APK is accepted
or installed by this packet, and no new-feature runtime coverage is inferred
from a pairing against the old app.

The retained [shared-ABI inventory](shared-abi-generated/inputs.json),
[rules](shared-abi-generated/rules.pro), [trace rules](shared-abi-generated/trace.pro)
and [diagnostics](shared-abi-generated/trace.log) are now included after independent
hash comparison. All **42 named classfiles**, **four dependency models** and
the rule hash match the retained compiled archive; its inventory is **59 members /
50 regular files**, including eight XML models. The generated boundary keeps
**75 types**. Trace warnings exactly match the ten recorded accepted diagnostics;
the five hidden-framework-method limitation remains. No generator was rerun.

[local-artifacts.json](local-artifacts.json) records hashes and sizes for the
retained APK/idsig, compiled archive, mapping, configuration, seeds and usage
under `.tmp/control-common-physical-floating-v7`. These files remain local;
no APK, compiled binary or mapping is copied into Git.

## New-feature stage remains separate

The [595-test JVM pass](../plugin-candidate-jvm/README.md) remains bound to
**`2a4d310`**, before subsequent fixes. Root has since integrated client budget
change **`ae738da`**, PhoneSession **`1c79a23`** (origin `515e928`) and fixture
**`1d7e829`** (origin `3bb9156`). The later [JVM v2 run](../plugin-candidate-jvm-v2/README.md)
passes **616 tests in 87 suites** on `1ac4a80`, separately archived; subsequent
[JVM v3](../plugin-candidate-jvm-v3/README.md) passes **621 / 88** on `a758641`.
The [new QA-only v2 APK](../plugin-candidate-qa-v2/README.md) is provisional and
uninstalled; its ABI pairing must not be confused with these old-app executions.
No final new-feature acceptance follows from these receipts. The preceding
[combined app build failure](../plugin-candidate-build-attempt1/README.md) remains
preserved, with no accepted APK or device install from that attempt.

[verification.json](verification.json) records build/static checks and links the
device stage to [device-verification.json](device-verification.json).
[manifest.json](manifest.json) distinguishes exact originals from the IME focus
projection; gzip members are lossless. Authored records are also hashed, and the
manifest excludes itself. No credential/token/authorization-proof values were
found requiring removal; public IME identity and launch-correlation nonces remain.
No test rerun, phone action, source edit, APK/image copy or binary transfer was
performed during archive work.

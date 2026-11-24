# B264 lifecycle/security lint disposition

Source-only review, 2026-11-24: **no confirmed blocking lifecycle/security defect
in the 14 reviewed warnings**. Session-long wakefulness and privileged CDP
compatibility remain material qualification risks. This is neither disposition
of all 151 warnings nor a final council ballot or production-readiness approval.

The [captured source manifest](source-before.json.gz) binds Control
`4eb949cbccfe52023bc91bc6baf18a36d39fe23d` and library
`b264272fba049b51ff157d997f3599c96a60fcba`. The ten flagged files and four supporting
files below matched their captured SHA-256 values at review. Lines refer to that
snapshot; later app, harness or library changes require their own evidence.

The [lint XML](lint-results-uiQa.xml.gz) contains 151 warnings. This review covers
**10 StaticFieldLeak + 1 Wakelock + 1 BatteryLife + 1 PrivateApi + 1
DataExtractionRules = 14**, with these source-based dispositions. Paths starting
`phone/` below are relative to `app/src/main/java/dev/aicore/app/`.

| Warning/count | Location and disposition |
| --- | --- |
| StaticFieldLeak / 6 | `phone/AgentRequests.kt:23,326`, `phone/mcp/AndroidMcpClient.kt:384,387`, `phone/PhoneAppTools.kt:9,10`, `phone/PhoneTunnel.kt:20,37,47`: application contexts are stored intentionally. PhoneAppTools and PhoneTunnel each receive object and field warnings. AgentRequestActivity closes its observer on destruction. No destroyed-Activity leak established. |
| StaticFieldLeak / 3 | `phone/PhoneSession.kt:1412`, `phone/BridgeAvailabilityService.kt:537,538`: current/staged sessions and staged root protection have explicit adoption, abandonment and teardown. PhoneActivity detaches presentation at destruction (`:2422`); retained execution callbacks use a WeakReference (`:379`). These ownership paths are not equivalent to an unmanaged static Activity reference. |
| StaticFieldLeak / 1 | `phone/TermuxWorkspace.kt:96,202`: the UI probe really retains its Activity as owner and through its callback. PhoneActivity supplies an eight-second deadline (`:830`); completion/timeout clears the check, and Activity destruction cancels it (`:2428`). No unbounded retention established on this path. |
| Wakelock / 1 | `phone/BridgeAvailabilityService.kt:285`: an AutoCloseable release handle transfers to BackgroundSessionProtection; replacement, stop and service teardown release the lease. The finally block covers acquisition failure before handoff. No concrete exceptional-path leak matching lint was found. Untimed wakefulness during an acknowledged idle session is intentional, and its energy cost remains unqualified. |
| BatteryLife / 1 | `phone/BatteryOptimizationAccess.kt:17,28`, `phone/PhoneActivity.kt:1643`: explicit user action requests exemption only when currently non-exempt, with a Settings fallback and platform state re-read. Lint's blanket wording does not establish a policy violation. The persistent remote listener supplies a functional rationale for exemption, not proof of distribution-policy acceptance. |
| PrivateApi / 1 | `phone/browser/cdp/OwnedCdpShellMain.kt:55`: ActivityThread.systemMain/getSystemContext reflection is an unsupported platform dependency in the privileged child. Startup failure emits a fixed unavailable reason; DirectCdpTransport (`:116`) rejects readiness and closes the child. No admission bypass or corresponding main-Activity crash path established; OEM/version compatibility remains limited. |
| DataExtractionRules / 1 | `app/src/main/AndroidManifest.xml:76` disables backup. `app/src/main/res/xml/data_extraction_rules.xml:4,15` excludes all listed domains from cloud backup and device transfer. Missing legacy fullBackupContent does not establish exposure while backup is disabled; the Android 12+ transfer exception is addressed by explicit exclusions. This is source reasoning, not an OEM backup/restore test. |

Public primary references verified during review: Android documents
[conditional exemption eligibility](https://developer.android.com/training/monitoring-device-state/doze-standby#support_for_other_use_cases),
[non-SDK interface compatibility restrictions](https://developer.android.com/guide/app-compatibility/restrictions-non-sdk-interfaces),
and [backup opt-out and Android 12+ transfer differences](https://developer.android.com/identity/data/autobackup#EnablingAutoBackup).
The exemption rationale above is an inference from Control's implementation,
not an external approval.

Two concrete validation conditions remain **unexecuted by this review**:

- Start an acknowledged background session, leave it idle with the screen off,
  then stop it. Measure wake-lock duration/energy and verify release after stop.
  Source ownership logic cannot establish acceptable battery cost; an arbitrary
  timeout would alter availability semantics.
- Exercise the direct privileged CDP route on a platform where either reflected
  method is absent or rejected. Expected outcome is unavailable readiness and
  child closure. This is a source-derived failure condition, not a reproduced
  device failure or evidence of compatibility across Android versions/OEMs.

The existing [archived JVM XML](app-jvm-results.tar.gz) reports **16 relevant
passing tests**, all with zero failures, errors and skips:

| Existing suite | Tests |
| --- | ---: |
| BackgroundSessionProtectionTest | 5 |
| BatteryOptimizationAccessTest | 4 |
| PhoneSessionOwnershipTest | 7 |

These are part of B264's existing results, not newly run tests. They exercise
logic, not Android wake-lock release under platform failures, heap retention,
energy consumption, OEM reflection or backup behavior. No production source
was changed; no build, test rerun or phone action was performed for this review.
The coordinator's **missing active-provider fixture remains unresolved**; this
document supplies no active-provider/recovery or performance qualification and
does not convert the archived offline failure into a pass. Runtime dispositions
remain in the [candidate evidence](README.md).

Recorded source SHA-256 values (full path except the `phone/` abbreviation above):

```text
82bfe4ee7e6744ef0836e6c1ccaba6f17d13407e9220f00db1068d330258d317  app/src/main/AndroidManifest.xml
88b413beb5b0aa4b20e149e26111f9f5d623e9dffb2d2cc8662585ceb713d186  phone/AgentRequests.kt
33fb71bcf231795938d256427ab640ddf7efffad39beb2896e25583e19e63290  phone/BatteryOptimizationAccess.kt
5953ee1829912cc123e32e1c3c0cdc261b174df01c2edec4736516b6e31410e6  phone/BridgeAvailabilityService.kt
f9a606934a457f938f6b721068d11c4e0fa756014a83f1d81813d696eaab2358  phone/PhoneAppTools.kt
4a92f89e1b6fdbfb56ddb34bcd1f8f764c8e0e422a394e77739fae3c92cc8d7d  phone/PhoneSession.kt
12e76d728467596f30b0ebc46169d3a78ba57cdcf8aa973adc1225ebb99845c3  phone/PhoneTunnel.kt
e3c4d920f4f046f9ada0ed5b8d3d2318a4b62a076d6a811612d479f0b08c6a78  phone/TermuxWorkspace.kt
b3d9cf25aff273b8915921c31e7e912a799f273fb5636755e2d7b65bef127b62  phone/browser/cdp/OwnedCdpShellMain.kt
1eb862ee2e120b5413fff3f10f985a9f24ccfcf7e924a0f6d72daa4810fca932  phone/mcp/AndroidMcpClient.kt
ccdc3a0e6399b7e44d66a276dc676c750c34ee28351a3c01e87cda8df5b59a49  app/src/main/res/xml/data_extraction_rules.xml
34ff80073006b3eacaaf9c8bbb15a699a7af75316f1f20f56553025aa5528c49  phone/PhoneActivity.kt
c9a3511cc3b1dbbd594f158a7a87d86b37c590eac6e002515e61ae02fe963ed6  phone/BackgroundSessionProtection.kt
6f149ae6e71bf8e32fbe2ab43dd57800d3cce0b27c6dc65b595b11b4467a67c2  phone/browser/cdp/DirectCdpTransport.kt
```

Receipt integrity: lint XML gzip SHA-256
`5c3b7c71b76a30daa3a501d05ec171e101e78771c2d1a51c3f17dbd3d62d7009`;
JVM archive SHA-256
`81e32b3c401903a10adc9e136a8f18a51de580da036e4f0d301130efd094fc31`.
The [archive manifest](manifest.json) binds the retained receipts; the source
manifest's decompressed JSON SHA-256 is
`7fba42433dcc3cdcd1bfd482d266e05fdfc3f018754989bce5312f00d8f244e9`.

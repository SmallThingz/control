# e4 current evidence and pending gates

Checkpoint: Home receipt through **2026-11-24 20:39:20 UTC**. Exact app
**`e4c20fbc9f47c9e24ac130fb42bb85cf97798ed9`**, library
**`e17bec64e38a2d4f1758f993dc1199a57b321a1a`**. These are evidence boundaries,
not authorization to relaunch, restore, resize or input into the preserved task.

| Gate | Recorded status | Remaining boundary |
| --- | --- | --- |
| QA build/JVM | [QA-only recovery passed](../e4c20fb-rd-build-recovery1/README.md); original **636 app / 561 library** JVM results retained | No JVM rerun; original daemon-stage failure remains failed and cause unclassified |
| Production-package release | [Built, signed and audited](../e4c20fb-rd-release/README.md): **7243010c…ba11c**, 34,490,539 bytes, exit 0, **150 lint warnings / 0 errors** | Unpublished and undeployed; static audit is not release runtime acceptance |
| Exact QA offline identity | [Accepted offline proof](../common-v8-e4c20fb-proof/replay-f23305fa/README.md) for **f23305fa…**, common-v8 **bf76b282…** | Symbol/declaration scope only; original baseline compiled configuration unavailable, five hidden SDK methods unverified; no physical/performance acceptance |
| QA installation | [Inactive update completed](../e4c20fb-qa-installed/README.md), signed **f23305fa…**, 34,564,441 bytes | Twelve collector comparisons pass; sampled equality and byte preservation do not establish semantic migration or authenticated active recovery |
| Initial Home fit | [Root visual review](README.md): readable, unclipped, unobscured Home; normal owned launch exits 0 | Home only; Settings visibility is not Settings review; no first-frame timing claim |
| Latest recorded task state | Same task **8831** / Activity **167045163**, hidden/fullscreen, no matched QA input window | Preserve hidden state, no relaunch. Change cause and unavailable selected/active snapshots remain unclassified; no QA defect established |
| Owned full onboarding/normal flows | **Pending** | Preserved onboarding and a Home launch do not establish an owned fresh onboarding path, Settings/credential privacy, empty editors or other full flows |
| Physical IME/input | **Pending** | No IME test or post-launch root UI input in this receipt |
| Performance | **Unaccepted** | No accepted equivalent baseline/candidate workload, latency, rendering or sustained-resource campaign |
| Active recovery | **Pending** | `runtime_recovery_established:false`; authenticated operations/recovery remain outside these observations |
| Production readiness | **Unaccepted** | Build, static proof, inactive update and Home fit do not close the remaining device, workload and final acceptance gates |

Release and offline-proof links refer to already integrated root packets
**8ff7194** and **93551f2**. This update reads their recorded outcomes and limits;
it does not replay their checks or duplicate their payloads. The
[main qualification handoff](../../../CONTROL_PRODUCTION_QUALIFICATION_20261124.md)
retains all historical failures and earlier bounded passes.

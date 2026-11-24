# Current final-candidate evidence index

**Qualification remains unaccepted.** This is a bounded evidence checkpoint for
2026-11-24, including the **18:19 UTC** new installation and subsequent
blocking fresh-onboarding visual result.
It supplements the [main qualification record](../../../CONTROL_PRODUCTION_QUALIFICATION_20261124.md),
whose current section was updated with explicit coordinator authorization.
Frozen app source is
`67361ac238073f0810562f89a7963f65b5189846`; the documentation starting points
were root `19f5704` and owned evidence branch `e0e2c49`.

## Installation epochs: do not transfer passes

- **Prior installation, UID 10709:** exact final QA was updated, fitted and
  exercised as archived below. Those observations remain valid historical
  results for that installation.
- **Package absent / v8 IME attempt 1:** [prelaunch failure](../final-673-ime-v8-attempt1/README.md)
  records `package_uid_unresolved`. Root reports removal since last-known
  18:00, exact QA path absent and only the test package UID 10710 returned.
  The attempt performed no install/launch/input; removal cause is not established.
- **New installation, UID 10716:** [actual receipts](../final-673-new-install-onboarding/README.md)
  verify the 18:19 install, same QA bytes, empty QA files, absent service and
  equal production/process/listener point samples. **No historical migration
  continuity.** Task **8818** launched normally, but root's first/settled visual
  reviews confirm a **blocking oversized Continue-only onboarding layout**.
  Onboarding is incomplete; no Continue/notification-prompt input or grants/calls.
  The later geometry change is unattributed; the metadata-reader error and
  cleanup request rejection are separate operator errors. No removal occurred;
  the externally adjusted window is preserved. Source cause remains under review.

| Artifact | SHA-256 |
| --- | --- |
| Final QA (both reported installation epochs) | `43960d5946cdb8fbf075b6f62ca3d0ebb3fa34d2e2a61f1dce95595416243628` |
| Common-v8 observer | `bf76b282748ace5f28b88cd596ad5b751209fe932db77121308736d45a6561cb` |
| Signed production-package release candidate | `d9ed757dc6097fb1773cde825a2f3d852b50e7c7b2f0e767caf01caa83bc3da7` |

## Actual evidence and its boundary

| Packet | Recorded result | Qualification limit |
| --- | --- | --- |
| [Final QA build](../final-673-qa-build/README.md) | Exit 0, 24m 20s; lint 150 warnings / 0 errors; 1,263 source hashes match | Original QA-only snapshot, before release completion |
| [Final release build/audits](../final-673-release/README.md) | Exit 0, 7m 38s; full release lint 150 / 0; two audit passes; APK/map rehashed on RD | Preview-mode receipts, unpublished; no production installation/runtime claim |
| [JVM v3](../plugin-candidate-jvm-v3/README.md) | 621 tests / 88 suites / zero failures, errors or skips; XML archive verified | `a758641`; 477 scoped inputs match final source, not an Android runtime pass |
| [Native final host](../native-626cd0c-final/README.md) | 199 passes, no failures/ignored/filters; format/doc pass, zero doc cases | Test revision `626cd0c`, disclosed host fixture adaptation; eight writers succeeded, no busy retry exercised |
| [Prior QA update/fit](../final-673-installed-fit/README.md) | UID 10709; 12/12 inactive-update checks; manual Home fit at rotation 1 | Prior epoch only; no active recovery/first-frame proof; immediate cleanup `gone:false`, later absence |
| [Prior private-v6 flows](../final-673-private-v6/README.md) | Offline/network/resume each one JUnit pass and reported 6/6 checks | Prior epoch only; four checks reproduce, two endpoint comparisons lack raw samples; bounded flows |
| [Prior v8 contract](../physical-floating-v8/README.md) | 11 JUnit passes; collector **failed**, 9/10 checks | Prior epoch; `primary_samples_equal=false`, cause unknown; zero Activities, no IME/performance workload |
| [Provider fixture](../provider-fixture-install-fit/README.md) | Installed and manually fitted/removed | Historical fixture result; no grants, calls or feature acceptance |
| [Final v8 IME attempt 1](../final-673-ime-v8-attempt1/README.md) | **Prelaunch failed**, UID unresolved | No instrumentation/launch/input result; separate from prior v8 mismatch |
| [New-install onboarding](../final-673-new-install-onboarding/README.md) | New UID 10716; portrait task 8818; **blocking Continue-only visual failure** | Fresh-data case not covered by earlier post-onboarding passes; no completed onboarding or cleanup |

## Failures retained, not replaced by later passes

[Native 198/1](../native-67361ac-rechecks/README.md),
[private-v4 admission/process failure](../discovery-normal-resume-attempt1/README.md),
[private-v5 empty-history failure](../private-v5-offline-attempt1/README.md),
[v6 IME blocked preflight](../physical-floating-v6-ime-attempt1/README.md),
[v6 IME executed failure](../physical-floating-v6-ime-attempt2/README.md),
[failed candidate build](../plugin-candidate-build-attempt1/README.md) and
[unqualified performance attempts](../performance/attempts-b264/README.md)
retain their original source/artifact/attempt boundaries. Later passes do not
explain an earlier unknown cause. No broad readiness or council pass follows
from aggregate counts.

## Archive integrity and next evidence

[Pending gates](PENDING_GATES.md) lists the required closure evidence.
[Verification](verification.json) records local link/manifest checks and
source/hash consistency. [Offline verifier](verify.py) reproduces the archive
checks from this checkout; it performs no build, device or network operation.
Run `python3 -B docs/qa/20261124-control-app/final-evidence-index/verify.py`
from the repository root. Its success concerns archive integrity only.

Four historical Markdown links target untracked `.tmp` compiled-model archives;
they are not portable checkout links. [Local retention checks](local-retention.json)
verify their exact root-retained files against archived hashes without copying
them. Historical packets and source hashes are unchanged; derived/minimized
receipts are checked as stored projections, never equated with omitted originals.
External URLs, phone-only images, private originals and live endpoints were not
revalidated. No current qualification is inferred from this index.

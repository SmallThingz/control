# e4 USB fresh installation — bounded public evidence

The coordinator completed **check, stage and fresh install, each terminal exit 0**,
on the distinct USB **M2101K7BG**, API 36, shell UID 2000, user 0. The
[reduced public phase receipts](install-01-public-results.json) report
`readonly_compatible` → `staged` → `fresh_install_verified`, with QA absent during
check/stage and installed for user 0 afterward. This is installation evidence;
**USB app UI/runtime and performance remain unqualified; production is not ready**.

App source remains **`e4c20fbc9f47c9e24ac130fb42bb85cf97798ed9`**, library
**`e17bec64e38a2d4f1758f993dc1199a57b321a1a`**. All three phases bind signed QA
**`f23305fa1652303d7d1855ffece459188a9dafc9c168459f54f138badf023c4e`**,
**34,564,441 bytes**. This packet changes neither source nor artifact.

Each phase reports equal device identity and production public samples. The
production comparison covers **shell-readable package/APK, AM process records
and service metadata at endpoints**. It does not establish continuous isolation,
listener equality or kernel process-birth identity. Private app data was
inaccessible; preservation/migration is not qualified. Wrapper
`wall_time_seconds` values are not total operation latency or performance results.
`requires_root_reconciliation:false` concerns coordinator reconciliation, not
Android root capability.

[Coordinator observations](operator-observations.json) separately report QA UID
**11519**, production UID **11316**, shell-readonly PM installed APK hash **f233…**,
no USB UI/root/grants/Settings actions and claim release reference **23635**.
Those UIDs and the installed PM hash are not fields in the minimal phase receipts.
The supplied private receipt bindings are retained without fetching their payloads
or independently rehashing them here:

| Private receipt | Coordinator-supplied SHA-256 |
| --- | --- |
| `install.final` | `c8d9dd44b724bad2d249790ac892b7b33cbf8ac2cb79961a4f1b561973583efe` |
| Installed identity | `e97823922b5c8422a5e5d5148b7a455f63762c95646705d22266310b2355b584` |

## Exact helper, review and retained failures

The archived [installer source](helper/usb_stage_install.py) is **26,989 bytes**,
SHA-256 **`f6f85f45fe94c493c2634990c8f60b4331051532acd99c1421e4c8607eb542e6`**.
This is a file hash, not a Git commit. The coordinator identifies it as the
executed helper; phase stdout does not itself contain a helper-source hash.
The [test source](helper/test_usb_stage_install.py), [usage](helper/USB-INSTALL-USAGE.txt)
and [validation checkpoint](helper/helper-validation.json) are retained byte for
byte. These archived scripts were not executed by the archivist.

| Retained evidence | Outcome and limit |
| --- | --- |
| [Original peer reproduction and correction review](helper/peer-review-347f-false-empty.md) | Original `347f5500…` discarded an exit-0 stdout dump-timeout diagnostic and accepted an empty sample. That failure remains; final f6 review closes this blocker through diagnostic rejection and coverage checks. Original pre-correction source bytes are not supplied here. |
| [Initial test log](helper/offline-tests-01.log) / [result](helper/offline-tests-01.result.json) | Exit **1**, test-file `SyntaxError: unmatched ')'`; unchanged failure. |
| [Corrected suite log](helper/offline-tests-02.log) / [result](helper/offline-tests-02.result.json) | Exit **0**, **13 tests**, **0.089 s**, before the final diagnostic-pattern expansion. |
| [Final focused guard log](helper/offline-dump-guard-03.log) / [result](helper/offline-dump-guard-03.result.json) | Exit **0**, **one test**, **0.002 s**, covering the final pattern change. Separate invocation, not 14 distinct tests on final source. |

The validation checkpoint's `device_executed:false`, review-pending and
compatibility-pending labels describe its earlier state and remain unchanged.
The later correction review closes the original source blocker; it inspected,
but did not rerun, the owner logs. The actual `readonly_compatible` phase above
separately supplies bounded device compatibility evidence. No earlier failure
is relabeled by the later outcomes.

## Public provenance and exclusions

The [earlier registry observation](public-registry-readonly-211054.json),
**21:10:54.330458 UTC**, preserves exact missing-package stdout and the empty
retained-user-0 package list. It is pre-install context, not installed identity.
The generic activity help body is represented by its hash/length; live device
inventory is reduced.

[Manifest](manifest.json) records every packet file's bytes/hash and original
source provenance for copied or reduced records. Live serial, boot UUID, port
and transport identifiers are replaced by canonical identity hashes in result
projections. The expressly requested exact helper/usage retain their configured
device binding. No APK, screenshot, private operator file, claim token or full
private process/service dump is archived. The mutable launch helper and its
tests are excluded while Kant corrects three findings.

[Verification](verification.json) records **15 passed / zero failed** consistency
checks on these new inputs only, including all nine validation-file bindings,
exact f6 source, phase/artifact agreement and preserved failures. No helper,
host tests, device action or historical archive sweep was rerun.

## Pending gates

| Gate | Current bounded status |
| --- | --- |
| USB fresh installation | Reported successful, exact signed f233, user 0; limited public endpoint comparisons above. |
| USB app launch, fresh onboarding, Home, Settings, grants, editors and IME | **Not executed/qualified by this packet**; no USB UI action reported. |
| USB effective freeform, root access and observer geometry | **Unverified**. Earlier global freeform 1 / package feature false does not settle behavior; `su` → `magisk` exists but was not invoked. CM observer is not qualified for USB geometry. |
| Private-data continuity, active recovery and performance | **Open**; fresh install and point samples do not establish these gates. |
| CM physical evidence | Remains the separate [bounded Home v2 observation](../e4c20fb-home-visual/README.md), with later hidden-state/ownership limits; no transfer of that pass to USB. |
| Release and final acceptance | Release remains built/audited and undeployed; no runtime/performance or production acceptance. See the [current qualification handoff](../../../CONTROL_PRODUCTION_QUALIFICATION_20261124.md). |

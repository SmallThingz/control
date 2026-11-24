# Integrated 52e candidate: bounded artifact and CM evidence

The app build began at Control `f446ea58d5baf6d40f91dd5126dcae83dec05a6a`,
pinning library `52e6d4fdc005059dac4863620cdfbfb84e75d1a6`. Its 434 recorded
runtime/build inputs are unchanged and match both that commit and
`29f581cda4d0b5bea4c5c572b0453f314cdda0a6`. The original private/physical test APKs each
have a frozen 19-file source manifest at `29f581c`; their selected runners differ.
Subsequent collector fix `b4edea0` and documentation updates are not new app builds.
Full source captures, build logs and results are archived here.

| Artifact | SHA-256 |
| --- | --- |
| Signed minified QA app | `34dd5021e819eacdceee5deafc0ba760018063d9764b266a09fbc77b938c53f8` |
| Signed private test APK | `af45caff1a0a375a7152c9d793cca5842ad1efcd391f16da3ad21f7deaccc591` |
| Original signed physical test APK, source `29f581c` | `ec7b9b207a15c1db1ac5c0f466b35c34d53296e53c91b589c6da29eaf4a1c7c8` |
| Signed production candidate, not installed | `82881e0e894c6f4578f140cee643909063e680ef72df1912a97231ad5a7b3b62` |
| Common v3 physical observer, harness source `3a937f8` | `360d221fed558d0c79c29c5b504a17b4b89cba3f8993a3143bfdb588021de954` |

Both app packaging audits pass their recorded package/version, signer, public
payload, non-debuggable and 16 KiB alignment checks. Independent local
`apksigner verify` succeeds for the four original signed APKs. The common v3
observer's verification is preserved in the linked observer archive below.
The QA app and test APKs
use certificate `52e99e059ac6720c9e09ff33766dca5eb90d97cead0ffa3566c60f18c7d01654`;
the production candidate uses
`7ec1120aabe42899d857c04fe90e24d4586cf3c4201b8a05b5dbcfb4ce49ffea`.
[The public signing receipt](production-signing-public.json) binds unsigned and
signed production APK hashes, signed size, public certificate and transfer delta.
Those bytes were independently matched. Signing location/private-key custody
remains coordinator execution provenance; a public signature does not prove it.

The app passes **549 JVM tests in 81 suites**, zero failures/errors/skips.
QA lint reports **0 errors, 151 warnings**; the archived release vital-lint
report says `No issues found.` Both app/test pairs independently reproduce
zero missing symbolic types, methods or fields and no duplicate app/test classes.
Each leaves **five hidden framework methods unverified**. These checks exclude
access, invocation kind, reflection and execution; they are not complete runtime
linkage qualification. APK construction does not qualify the physical tests.

## Completed CM observations

**Normal resume passed:** one actual CM test, 5.757 seconds, on display 274.
The terminal stream binds the exact QA/private APK hashes and public signer.
All 26 numbered phases are present in order, from uptime `393994645` through
`394000350`; four owned Activities were tracked and the display was released.
The explicit post-onboarding fixture verified empty credential editors, no
pending Apply and disabled agent requests before exercising synthetic drafts.
It then verified draft retention through actual Activity recreation, Undo,
preference persistence through Activity relaunch, and restoration through normal
Apply followed by another relaunch. Relaunch is not process-death recovery.

This result resolves the previously blocked recreation/persistence portion for
this fixture. It does **not** rerun fresh onboarding or the full original
onboarding/Undo/Back-discard sequence on 52e. The earlier a39 startup pass and
normal/physical failures remain [historical evidence](../a39-integrated-candidate/README.md).
Normal-resume primary isolation is **not established**: the saved reduction
reports `external_primary_request_observed=true`; unchanged endpoint samples
do not establish continuous isolation or attribute that request to the app.

**Physical IME binding and direct app protocol passed:** one actual CM test,
2.599 seconds, six ordered phases at uptime `395455966` through `395457428`,
on physical display 0. One owned Activity was cleaned up and the selected IME
remained unchanged. The actual Settings editor owned focus, was served by the
existing IME and had visible IME insets. Separately labeled direct app
InputConnection checks passed composing replacement, selection/commit/delete,
NEXT focus transfer and DONE hiding; synthetic drafts were restored empty.
The receipt explicitly records `physical_real_ime_composition_exercised=false`.
This proves the observed binding/visibility and direct app protocol, **not
keyboard-driven composition** or performance.

This run paired app `34dd5021…` (runtime-equivalent target source `29f581c`,
library `52e6d4f`) with **common v3 physical observer**
`360d221fed558d0c79c29c5b504a17b4b89cba3f8993a3143bfdb588021de954`.
The observer's harness source is `3a937f8`, its build base is `897b0bc`, and
its build target retained baseline library `2ad`; these are not target-app
source labels. `common-v3-physical-provenance.json` binds the separate identities
to the terminal stream and [frozen observer receipts](../performance/baseline-artifacts/README.md).
This run did not use the earlier `ec7b9b20…` physical test APK. Raw receipts
are preserved as `common-v3-physical-*`. The future b264 app is not built or
qualified by this result and still requires its own IME rerun.

**Inactive QA replacement passed its bounded checks:** installation replaced
the a39 QA app (`c7aa1a42…`) with the signed 52e QA app (`34dd5021…`) and retained
QA UID 10709. The single observed onboarding preference file retained its
115-byte size, hash and UID. QA service/listener inactivity checks passed;
production APK/UID, process identity and listener metadata matched at the two
sample points. The install stream records both successful installations and
`QA_REPLACEMENT_COMPLETE`. The archived comparison was independently reproduced.
It explicitly records `same_apk_reinstall=false` and
`runtime_recovery_established=false`. File equality is not semantic migration
acceptance; these samples do not prove active transport recovery or uninterrupted
production operation. The production candidate was not installed.

The first collector receipt is preserved as `update-collector-first-failure.txt.gz`
with `android_command_failed`; it is not an app failure. Collector fix `b4edea0`
isolates Android commands from inherited Termux linker settings. An independent
rerun of its **17 synthetic offline tests** passes; later device snapshots and
the inactive comparison are preserved separately. No active recovery is inferred.

## Offline admission attempts and open work

**Offline attempt 4 was admitted and failed:** one actual CM test, 19.325 seconds,
with `AssertionError: Timed out: browser tab count`. The terminal stream binds
the same QA/private APK hashes above. All 11 numbered phases are present, from
uptime `394473976` through `394493306`; one owned Activity was tracked and
display 275 was released. The stream records provider-switch/hidden-draft Undo,
request-dependency Undo and opted-out integration milestones before the browser
failure. This is not an offline-flow pass. Cause remains under investigation;
the receipt does not establish whether the timeout is a fixture or production defect.

The attempt-4 endpoint comparisons report unchanged sampled primary state,
but full isolation remains **not established** and the interval reduction
reports `external_primary_request_observed=true`. Cleanup success and unchanged
endpoints do not erase the failed assertion or establish continuous isolation.
Raw before/after captures, the terminal test stream and summary are preserved
as `offline-attempt4-*`. The separate normal-resume pass remains unchanged.

The first three offline attempts were **not admitted**, with **no instrumentation
or JUnit invocation**. Those admission captures report the primary IME
shown. Attempts 1 and 2 have recovered explicit `offline-attemptN-before.json.gz`
records; attempt 3 additionally has a terminal gate stream ending
`QA_ADMISSION=primary_ime_not_hidden` and a summary with `admitted=false`.
That summary's `passed=false` is an admission disposition, not a failed app test.

The coordinator reported a filename collision during attempt 2 and recovered
both earlier captures from their operation records. The original
`offline-before.json.gz` is retained and is byte-identical, after decompression,
to recovered attempt 2. It is a duplicate capture, not another launch attempt.
No network-flow terminal
receipt is included at this checkpoint. Later admitted offline/network or
physical runs must be archived with their own exact artifacts and terminal
receipts before changing these statuses. Beyond the bounded 52e binding/direct
protocol pass above, keyboard-driven composition and accessibility remain
unqualified. No paired-performance, active-recovery or production-readiness
acceptance follows; this archive contains no A/B performance measurements.

## Archive integrity and retained artifacts

`manifest.json` binds each public receipt's original path, encoding, size and
SHA-256 plus its stored size/hash. Already-compressed inputs are preserved
byte-for-byte; newly compressed inputs use deterministic gzip. The manifest
excludes itself and this README. `verification.json` and `recovery-host-tests.txt`
are derived local checks, not additional device observations.

The original signed APKs and R8 maps remain in `.tmp/control-52e-candidate`,
`.tmp/control-52e-private` and `.tmp/control-52e-physical`; their artifact and
mapping hashes are recorded in `verification.json`. They are not duplicated in
this receipt archive. The common v3 physical APK/map remains in
`.tmp/control-common-observer-v3/physical`, bound by the linked observer archive
and `common-v3-physical-provenance.json`. The root's app-build cleanup does not remove
those staged artifacts. The coordinator's generated-output retirement receipt
is also preserved: six superseded root-owned native-ui build directories were
removed, with current 52e/a39 source caches and evidence retained. This receipt
does not claim the deleted generated outputs can still be replayed locally.

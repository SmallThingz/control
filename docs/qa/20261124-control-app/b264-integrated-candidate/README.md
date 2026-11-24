# b264 integrated candidate: artifacts and bounded runtime evidence

The b264 app has a completed build, passing signed packaging audits, bounded
observer compatibility reviews, and normal-resume, offline, public-network and
physical IME functional passes within the scopes below. The earlier v3 offline
failure remains preserved. Production readiness and performance remain unqualified.

## Build and signed artifacts

Build source is Control `4eb949cbccfe52023bc91bc6baf18a36d39fe23d`, with library
`b264272fba049b51ff157d997f3599c96a60fcba`. All **434 captured inputs**
independently match that commit. The terminal log records **BUILD SUCCESSFUL
in 11m 51s**, 172 tasks; the result records exit 0 and unchanged source. The
selection includes QA/release assembly, QA unit tests and full QA lint; the
common observer APKs were built separately.

Archived JVM XML independently totals **549 tests in 81 suites**, zero
failures/errors/skips. Full QA lint XML contains **151 warnings, zero errors
or fatal findings**. These results remain separate from the library's
[561 JVM / 75 CM component passes](../../20261124-cloud-probe/evidence-b264/README.md).

| Signed artifact | SHA-256 | Bytes |
| --- | --- | ---: |
| QA app | `81b4d8f879c189dde86100f1053551a81cc9a61ea417bc42834b17a06c50a5de` | 34,548,057 |
| Production candidate | `e0b94b3f9ee72ca30aebba70f4f2f6ac2fb7ef2a88f9359935aa74afd2ed0a08` | 34,474,155 |

Local APK and mapping hashes/sizes independently match the saved passing audits.
The preview audit binds QA package `app.smallthingz.control.uiqa.cloud`, version
`0.1.0-uiqa.cloud`, code 36 and certificate `52e99e05…`. The production audit
binds `app.smallthingz.control`, version `0.1.0`, code 36 and certificate
`7ec1120a…`. Both audit signatures, manifests, absence of bootstrap credential
assets and 16 KiB packaging. Neither APK is debuggable; only QA is shell-profileable.
Full public certificate fingerprints are retained in the receipts.

The public production-signing receipt's unsigned/signed/delta hashes and sizes
were independently matched. Its signing-location and key-custody statements
remain coordinator provenance, not facts proven by a signature. This archive
does not establish installation of the production candidate.

## Observer compatibility

Private observer `06c271ba8a985b04c7e646585c80901e232c9263b831467edd23af435b05159d`
and physical observer `360d221fed558d0c79c29c5b504a17b4b89cba3f8993a3143bfdb588021de954`
use harness source `3a937f877848a4c97b677f7c759a9fc0dd59a75e` and baseline
build base `897b0bca204d70ed4ae4f39bd1fc5c2bbfd3cc0b`. Those are observer
revisions, not this app's source. Their earlier build/signing provenance is
in the [common-observer archive](../performance/baseline-artifacts/README.md).

Kierkegaard's completed reviews bind each exact observer to signed QA app
`81b4d8f8…`: **zero duplicate definitions and zero missing types/methods/fields**;
original identities/signatures cover **56 types, 52 methods, 15 fields and six
shared jars**. Each linkage receipt leaves **five hidden framework methods
unverified**. All report input hashes, APK/map/configuration bindings, six jar
hashes and both candidate runtime-model hashes were independently checked for
archival. This review did not rerun the original-symbol analysis.

Both runtime-model XML files are preserved here, so archival no longer depends
on `app/build`. These static checks do not establish access, invocation kind,
reflection, body equivalence, runtime admission, IME, rendering or performance.
The invalid v2 observer remains invalid; these results do not rehabilitate it.

The later **private v4** observer is
`cb2aa0ed89354fbf7586daf718d7f32cba7b5c21c608ffc697d001bff896511b`, with
harness source and build base `202e6ec268e5a092b7e00044be82fbf5bab67183`.
Its test-only change selects the New tab create action within the visible Tabs
pane, outside the scrollable tab list. The signed app remains `81b4d8f8…` at
source `4eb949c` with library b264. The [final static packet](../common-observer-compatibility/README.md),
committed as `fc4f7bd`, binds v4 to this app with zero duplicate/missing symbols,
the same 56-type/52-method/15-field original-identity review and five unverified
hidden framework methods. All nine packet hashes and the exact v4 runtime
bindings were checked for this archive; static analysis was not rerun.

`device-install.txt.gz` preserves the initial app/v3-private installation
hashes and success records. `device-v4-install.txt.gz` preserves the later
v4-private test APK hash and successful installation. These are QA installs,
not evidence that the production candidate was installed.

## Actual CM results

All runs below use the same signed QA app. Each terminal stream verifies its
actual app/test hashes, certificate and target source. Observer generations
remain explicit; the passing normal-resume test was not rerun after a test-only
selector repair.

| Selection | Observer | Result | Phases | Cleanup |
| --- | --- | --- | ---: | --- |
| Normal resume | Private v3 | 1 pass, 4.768 seconds | 26 | Four Activities; display 286 released |
| Offline, historical failure | Private v3 | 1 test / 1 failure, 4.615 seconds | 12 | One Activity; display 287 released |
| Physical IME binding/direct protocol | Physical v3 | 1 pass, 2.681 seconds | 6 | One Activity; owned cleanup; selected IME unchanged |
| Offline | Private v4 | 1 pass, 6.348 seconds | 15 | One Activity; display 288 released |
| Public network | Private v4 | 1 pass, 3.868 seconds | 15 | One Activity; display 289 released |

Normal resume is an explicit post-onboarding fixture: synthetic draft retention
across Activity recreation, Undo, and preference Apply persistence/restoration
across Activity relaunches. It does not rerun full fresh onboarding or prove
process-death recovery. Its phase interval is uptime `396688718..396693448`.
Primary endpoints changed; its metadata does not report an external primary
request, but **isolation remains not established**.

The historical v3 offline run completed provider-draft Undo, request dependency/Undo, opted-out
integration and rejected-navigation/empty-history milestones, then failed with
`Ambiguous semantic ACTION: rc_browser_new_tab`. Its complete failure receipt
remains unchanged; the later v4 pass does not turn that invocation into a pass.
The selector ambiguity did not independently establish an app action/security
defect. Command exit 0 does not override its explicit JUnit failure.

The v4 offline run additionally completes new-tab creation, closing the current
tab while restoring the preceding draft, and closing the last tab/returning Home.
It verifies provider switching and hidden-draft Undo, request/overlay preference
dependency and Undo, opted-out integrations, and rejected HTTP navigation with
empty start-page history. It does not exercise sessions, external navigation,
provider grants, permission screens or the History popup. All 15 phases are
present, uptime `397167062..397173397`, with owned cleanup. Endpoint samples
changed without a reported external primary request; isolation remains unproven.

The v4 network run completes one public HTTPS document (`https://example.com/`),
observed title/address/security state, same-document fragment history, app Back,
tab switching/removal and renderer/history restoration. It observes the saved
visit on the start page, closes tabs and returns Home, leaving one public saved
visit in QA data. **Forward uses the real renderer's public history API**;
this does not qualify the Forward UI popup/action, History popup, cross-document
navigation or redirects. All 15 phases are present, uptime
`397238142..397241900`, with owned cleanup. Endpoint samples are unchanged and
no external primary request is reported; isolation still remains not established.

Physical IME runs on display 0 and verifies actual editor binding/visibility,
then direct app InputConnection composing replacement, selection/commit/delete,
NEXT focus and DONE hide. It restores the synthetic draft to empty. All six
phases are present, with owned cleanup and unchanged selected IME. The receipt
explicitly records **keyboard-origin composition was not exercised**. Before/after
metadata contains point samples only; no interval isolation is established.

Keyboard-origin composition, broader browser UI/cross-document coverage, paired
performance and active recovery remain unqualified. Root owns the performance
measurements; no conclusion is inferred from an in-flight capture or these test durations.
Prior 52e/a39 failures remain in their original archives.

## Receipt integrity and retained inputs

[manifest.json](manifest.json) binds **47 compressed receipts** to source paths,
sizes and SHA-256 hashes, including complete runtime streams and before/after
reductions. `verification.json.gz` contains derived checks and explicit limits.
Raw evidence and full mappings remain in the coordinator's
`.tmp/control-b264-candidate` staging directory. The old signed production APK
`e0b94b3f…` is now retained at its verified RD location in the
[four-artifact relocation receipt](../discovery-candidate-signing/artifact-relocation-fourth.json);
only its exact cloud duplicate was removed. It is not lost. Mapping hashes are archived;
APKs, signature deltas, private keys and credentials are not copied here.
No phone command, build, raw-evidence deletion or output cleanup was performed
for archival.

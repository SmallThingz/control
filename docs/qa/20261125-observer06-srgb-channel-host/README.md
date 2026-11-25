# Observer06 reuse on sealed sRGB-channel QA

**The retained observer06 is statically compatible with the sealed7530138/7e4b
candidate. No observer rebuild is indicated. A fresh ROOT-only full100 packet is
prepared; candidate runtime and performance remain pending.** This lane made no
device, ADB, CM, UI, build, emulator, foreign-session or protected-process calls.
It did not decode or rerun any b4 capture.

| Artifact | Exact identity |
| --- | --- |
| Signed QA, 34,552,153 bytes | `d3e8eef41bdec5c3f07b9323b3bad8417de0d38e781acd29c575086f9deee52f` |
| Actual built Control source | `7530138778fd37429fe5d9f00834b32426edfd2e` |
| Actual library | `7e4b0c382d255d4251e60c81306c35a2eeb1977d` |
| Mapping, 18,446,065 bytes | `5d9d2bfe7d5ccd2135714a31baf73ddb2902b730a173fdc0ba34cd3d5835abf9` |
| Retained observer, 836,385 bytes | `06fcdc3421bffbac24b8e434a33c5d3f2c23f0bec83feb21c8e4d9c8d869c03c` |

The observer retains source3d8c/librarye17 and original e4/f233 build-target
provenance. The candidate's compiled test classes and the separately built
three-method NativeUI numeric fixture are not the selected observer.

Pascal's sealed QA handoff48df0069 was received through build topic25365 and
acknowledged25373 before review. Its55 captured packet files, signed APK and
producer signing/audit receipts were hash-verified. The later
[completed handoff](evidence/completed-handoff.json), SHA256
`feec95a7798df9b21b41cb607db32777a6fec2a292077f3fe703d5c37fcb891c`,
matches the original QA source/library/APK/capture exactly. The cloud public
copy and canonical RD copy have identical bytes. The initial handoff's historical
`release_pending:true` remains preserved, not rewritten.

[Completion binding](evidence/completion-binding.json) verifies the final QA
mapping/configuration, signed payload receipts, source inventories, runtime model
and NativeUI compiled delta. Only `SelectionContrastKt.class` changed in that
compiled library delta. No release, fixture or signing test was rerun here.
The canonical QA path is:

```text
/mnt/downloads/dev/ai/control/.worktree/srgb-channel-qa-rd/.tmp/qa-build-srgb-channel-20261125/artifacts/control-uiqa-signed.apk
```

## Static checks, original hold and exact resolution

The unchanged DEX linkage checker passes: 2,281 app and941 observer definitions,
zero collisions, no missing types/methods/fields. The external target boundary
contains56 types,52 methods and15 fields, with full descriptors and inherited
declaration lookup. There is no direct Control/NativeUI implementation type in
the observer's external boundary. All eight original shared dependency JAR
hashes match the candidate's runtime model, and all75 exact kept types exist.
The compiled keep section equals the original keep file. The actual signed
APK's R8 marker matches its sealed mapping.

The retained compiled TypedRetrace reader supports45 explicit typed inverses
and22 combined omitted identities (seven abstract methods,15 fields). All
omitted-entry restrictions remain intact. The initial wrapper changes only eight
input literals from the b4 wrapper; the four reader modules and original flag
reconciliation source are byte-identical. No reader compilation, control rerun,
heap cap or runtime watchdog was introduced.

Two original failure results are preserved:

- [Strict cross-format comparison](evidence/review-01/identity.json), SHA
  `4b538a46a9fdd62a1e90a72fa1601939979e44837fcab3ec3129bad50750bc8a`,
  exits1 on the same ten raw JVM/DEX flag differences retained previously.
- [Raw-parent reconciliation](evidence/review-01/compatibility.json), SHA
  `2e1ccc3130763b42b15512947baa473af8e26d03b85fe4925280e3d50aa63e39`,
  remains `UNRESOLVED`. All referenced member identities/access flags/kinds pass,
  but seven external classes and one additional declaring class have differently
  spelled R8 parent descriptors. The pipeline assertion failure is retained.

This hold was reported before preparing full100 or considering a rebuild.
For example, retained903 uses `Llp;` where the candidate uses `Lkp;`; both pinned
mappings uniquely identify `kotlin.Function`. The one-off
[parent-name supplement](evidence/review-01/review-parent-renames.py) reuses the
existing mapping, DEX and original-JAR readers to resolve the exact difference.
It requires unique class inverses, declarations in the same original shared
JARs, identical ordered original parent vectors, identical class flags and
matching app/platform ownership. Unmapped platform parents require exact
identity in the pinned platform JARs; an unknown parent is not accepted by
fallback. Both mappings are also checked against their actual APK R8 markers.

The complete check covers60 boundary roots and71 reachable app ancestor types.
Eight direct boundary parent vectors differ only in R8 spelling; all normalized
vectors and ancestor flags match. Every prior non-parent member check is
retained. The original failure files are not edited or relabeled.

The final [compatibility receipt](evidence/review-01/compatibility-parent-renames.json)
is54,220 bytes, SHA256:

```text
66c42de0e6f0f675402f76abd4ede47bc6b7af08dd20768dfa04501baaaea153
```

A separate exploratory import typo (`ModuleNotFoundError`, chunk7342) ran no
review function and wrote no file; its failure record is also retained. All
sealed and review inputs were rehashed unchanged after the successful review.

Limits remain: five exact hidden SDK delegation methods are unverified;
invocation-opcode/access-context execution, reflection, resource/selector
semantics, initialization, method bodies, Android numeric behavior, IME,
rendering and timing are not proved. R8 markers bind the recorded mapping but
are not a cryptographic build attestation. Historical proof4972 and its baseline
limitations remain historical; no fresh baseline/campaign acceptance is claimed.

## Prepared ROOT-only full100

```text
P=/mnt/downloads/dev/ai/control/.tmp/observer06-srgb-channel-host-review-20261125-01/full100
B=/mnt/downloads/dev/ai/control/.worktree/e4c20fb-final-rd/.tmp/usb-qa-e4-20261124
attempt=$B/active-srgb-channel-full100-01
```

The attempt path was absent at staging. ROOT must first finish its current
unchanged-b4 native turn and owned cleanup. ROOT separately owns any later
candidate update and fresh Home/Settings/lower-fields/Back fit and exact closure.
No prior b4 task, fit, admission, nonce, caller sample or expiry is reused.

| Prepared file | SHA256 |
| --- | --- |
| [run-srgb-channel-full100.py](run-srgb-channel-full100.py) | `610399b5b9a6b2eb04acb1d0e084ea1d9e8b77f2276702c7b8ab8bca76de1774` |
| [full100-profile.json](full100-profile.json) | `1b36629e9c5e30fec02b3633be6f69dc117305f57edb4c2ace6b9d3677c098d4` |
| [run-root-only.sh](run-root-only.sh) | `0850c402206b59297789e5d3826e7a88b9d70141fe4e033fc1d7ab39eeed2896` |

All driver function ASTs equal the executed b4 driver8c0007. Only seven top-level
identity/label/docstring literals changed. Observer06, helper8ad, enginef6f85,
reader6ef7 and adapterf07d remain pinned. Whole-class
`dev.aicore.app.phone.qa.ControlPhysicalPerfTest`, `perf-active`, both JUnit
methods,100 navigation +100 edit/Undo +100 theme/Undo cycles,301 snapshots and
250ms settling are unchanged. Geometry remains1000x1600/421dpi/rotation0/display0,
external-floating-fresh-v4, bounds[40,300,1040,1900]. No shortened substitution,
method filter, new budget, cycle cap or fixed runtime watchdog exists.

[Host controls](host-controls.json) pass one valid interface and eight rejected
stale/altered inputs, including the old b4 APP/SOURCE/libraryd3. Only interface
construction ran; observe/run/main and transport modules were not invoked.
Shell syntax passes. [Staging verification](evidence/full100/staging-verification.json)
binds exact bytes, effective-user ownership, nonsymlink paths, profile0600,
packet0700, all three transport helpers and all eight analyzer/profile files.

After actual fresh evidence exists, ROOT sets `CANDIDATE_FIT` and
`CANDIDATE_ADMISSION` to its absolute private0600 JSON paths and executes once:

```sh
bash /mnt/downloads/dev/ai/control/.tmp/observer06-srgb-channel-host-review-20261125-01/full100/run-root-only.sh
```

Admission must bind the exact driver/profile above, the finished fresh fit's
byte hash, current device/focus/IME and ROOT's integer dispatch expiry:

```text
schema: control-usb-physical-active-srgb-channel-diagnostic-admission-v1
purpose: candidate-usb-srgb-channel-perf-active-diagnostic
mode: perf-active
attempt_id: active-srgb-channel-full100-01
compatibility_receipt_sha256: 66c42de0e6f0f675402f76abd4ede47bc6b7af08dd20768dfa04501baaaea153
```

`allowed` and exactly these eight checks must each be literal true:
`manual_home_settings_fit`, `onboarding_complete`, `unused_empty_editors`,
`notification_normal_choice`, `observer_audit_and_symbol_proof`,
`helper_reviewed`, `no_external_change`, `no_conflicting_input_or_recording`.
No affirmative fixture is supplied. The driver binds fit bytes but does not
validate their schema or observations, and the compatibility hash is supporting
provenance, not an independently checked driver field. ROOT owns those semantics.
Dispatch expiry does not limit the runtime of an already dispatched workload.

Existing UID11519/app/observer/runner identity, inactive QA task/service/
instrumentation, caller/IME/external-state, private exclusive output, fresh nonce,
probe/launch and no-retry guards remain unchanged. Never reuse or erase a prior
attempt path. Preserve unknown/failed outcomes and let the stream drain to a
known terminal. ROOT owns actual scoped endpoint reconciliation and cleanup.
Semantic QA inventories do not imply raw global registry byte equality.

## Pending analysis and custody

[Analysis binding](analysis-binding.json) retains the exact existing decoder,
`inspect_attempt`, metrics and observer profilea4fd. Absolute gates remain
**p95<=0ms and p99<=1000/recordedHz ms**. Existing CPU, memory, missed-fraction and
event-proxy eligibility/comparison rules are unchanged. A single unpaired run
cannot establish campaign acceptance. Current terminal, postcheck, stdout and
retrieval hashes remain null, with decode/inspection counts zero.

The prior b4 full100 failure and three unattributed callbacks remain preserved;
no b4 reanalysis or decoding was performed. Future decoding requires ROOT's
actual known terminal/drain and scoped preservation receipts for this new
artifact. No historical capture hash is substituted.

The [transfer manifest](evidence/transfer-manifest.json), SHA
`2fa451e4cfe3373f4df962ac4b29bdb165e8e23067d632788a546a08780ab291`,
binds38 original text artifacts totaling298,811 bytes. All copied bytes verify.
The43,588-byte RD archive `public-compatibility-evidence.tar.gz` at the namespace
root has SHA `cc4302efb71886f6a5a4adc71e3b0600b802b58be3f305d2ebdb6d2eda50342e`.
Heavy APK/JAR/mapping inputs remain at their canonical producer paths. Shared
tracked RD files and all previous captures/failures remained read-only.

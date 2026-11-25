# Observer06 reuse on sealed hidden-controller QA1037856

**The existing observer06 is statically compatible with the sealed b4 candidate.
No observer rebuild is indicated. The fresh full100 packet is prepared and has
not been executed by this host lane. Candidate runtime and performance remain
unverified.** All work was host-only in owned scratch. No device, ADB, CM, UI,
emulator, build, protected-process inspection or broad process scan occurred.

| Artifact | Exact identity |
| --- | --- |
| Candidate QA, 34,552,153 bytes | `1037856f948024f5040f8ac4d6b29741d91a9a0f9b23a49bfbf747bd7a55d2c8` |
| Actual built source | `b4d1fae436b01b18ee74a29929b34837977dbbaa` |
| Unchanged library | `d3aced695a49d193f32edfb9abb21236c5147bfc` |
| Actual R8 mapping | `9b78dfa61b927678bff8fc71c3814e6814960dd58f1faf2b6ab552c1ded1c45a` |
| Retained observer, 836,385 bytes | `06fcdc3421bffbac24b8e434a33c5d3f2c23f0bec83feb21c8e4d9c8d869c03c` |

Observer provenance remains source3d8c/librarye17, originally built for e4/f233.
Neither main's cherry-pick045b571 nor the candidate's compiled test classes
replace those actual artifact identities. The reused NativeUI test fixture is
also separate from the selected observer.

Pascal's [completed handoff](evidence/completed-handoff.json), SHA256
`444fa7017d5d465b47cf098dc3498bd309cb911e3ddda6fe5192d157dd373f49`,
was sealed before review. [Sealed inputs](evidence/sealed-inputs.json) bind the
signed APK, source inventories, configuration, mapping, resolved runtime model
proof and producer's signing/payload audit receipts. Their hashes were verified
before and after review. Signing audits were retained, not rerun. The actual
candidate APK is:

```text
/mnt/downloads/dev/ai/control/.worktree/hidden-controller-qa-rd/.tmp/qa-build-hidden-controller-20261125/artifacts/control-uiqa-signed.apk
```

## Existing compatibility checks and retained limits

The unchanged DEX linkage checker passes: 2,281 app and 941 observer definitions,
zero collisions, and no missing types, methods or fields. Its target-owned
boundary is 56 types, 52 methods and 15 fields, with full descriptors and
superclass/interface lookup. No direct Control/NativeUI implementation type is
in that external observer boundary.

All eight original shared JAR hashes match the retained observer dependencies
and the candidate's freshly read runtime model. All 75 kept types exist in those
JARs. The compiled candidate keep section equals the exact original keep file.
The new mapping's full incoming/outgoing scan and the APK's actual R8 marker
match. The existing compiled TypedRetrace reader supports 45 explicit typed
inverses and 22 combined omitted identities (seven abstract methods, 15 fields).
No reader compilation, control rerun, unknown-identity fallback, heap cap or
runtime watchdog was introduced.

The [strict cross-format result](evidence/review-01/identity.json) retains exit1:
the same ten raw JVM/DEX flag differences seen previously. The unchanged
[reconciliation](evidence/review-01/compatibility.json) exits0 and establishes
`STATIC_COMPATIBLE_WITH_RETAINED_OBSERVER`: every referenced DEX member's flags
and kind, and every external class's flags and parents, match the exact903/06
pairing that completed full100. The 22 omitted-entry restrictions remain intact.
The final compatibility SHA256 is:

```text
2853567dd4ecf5f32df4cbbf78894384f0026dc8464e6c52ded2f582401dd5b8
```

Only nine input literals changed in the existing identity wrapper; its algorithms
and all four underlying reader modules are unchanged. The reconciliation source
is byte-identical. See [source adaptation](evidence/source-adaptation.json) and
[executed commands](evidence/commands.json). Inherited `spacing-link.json` and
`spacing_dex_flags` labels are retained inside this separate evidence namespace;
their app field binds QA1037856. Original3c16 results were not rewritten or rerun.

This is bounded static linkage/identity evidence. Five exact hidden SDK
delegation methods remain unverified. Invocation opcode/access-context execution,
reflection, resources/selectors, initialization, method bodies, IME/rendering and
timing are not proved. Historical two-app proof4972 remains historical; no fresh
baseline pairing or campaign acceptance is claimed. Existing baseline proof
limitations and all903/3c16 timing failures remain preserved.

## ROOT-only fresh full100 packet

```text
P=/mnt/downloads/dev/ai/control/.tmp/observer06-hidden-controller-host-review-20261125-01/full100
B=/mnt/downloads/dev/ai/control/.worktree/e4c20fb-final-rd/.tmp/usb-qa-e4-20261124
attempt=$B/active-hidden-controller-full100-01
```

The new attempt path was absent at staging. Never reuse, erase or rename an old
attempt to bypass exclusive creation. ROOT alone owns USB and supplies its
separate current candidate update/fit and owned-task closure evidence.

| Prepared file | SHA256 |
| --- | --- |
| [run-hidden-controller-full100.py](run-hidden-controller-full100.py) | `8c0007a86f9d1ffc828ad5978c703fdfe15cd963964a1e52b699c23c40012289` |
| [full100-profile.json](full100-profile.json) | `e41f018158a608b1c09c8ef3be9b2248432670650f20f027ef9c80a6d2bb221d` |
| [run-root-only.sh](run-root-only.sh) | `6ec1311f50311814a527edce4b40d821938e6886939ecc185008cd42a4cf0f19` |

Every driver function AST equals the actual3c16 driver20ee. Only six top-level
identity/label/docstring literals changed. Libraryd3, observer06, helper8ad,
enginef6f85, reader6ef7 and adapterf07d remain pinned. Whole-class
`dev.aicore.app.phone.qa.ControlPhysicalPerfTest`, `perf-active`, both JUnit tests,
100 navigation +100 edit/Undo +100 theme/Undo cycles, 301 snapshots and250ms
settling remain unchanged. Geometry is1000x1600/421dpi/rotation0/display0,
external-floating-fresh-v4, bounds[40,300,1040,1900]. There is no shortened
substitution, method filter, new budget, cycle cap or fixed runtime watchdog.

[Host controls](host-controls.json) exercise only interface construction: one
valid profile and eight rejected stale/altered inputs, including old3c16 APP and
SOURCE. No transport module or observe/run/main was invoked. Shell syntax passes.
[Staging verification](evidence/full100/staging-verification.json) verifies exact
file bytes, effective-user ownership, nonsymlink paths, profile0600 and packet0700,
all three existing transport-helper hashes and all eight analyzer files.

After ROOT has actual fresh evidence, set `CANDIDATE_FIT` and
`CANDIDATE_ADMISSION` to its absolute private0600 JSON paths, then execute once:

```sh
bash /mnt/downloads/dev/ai/control/.tmp/observer06-hidden-controller-host-review-20261125-01/full100/run-root-only.sh
```

No affirmative fit or admission fixture is supplied. Admission must bind the
exact driver/profile above, the finished fresh fit's byte hash and:

```text
schema: control-usb-physical-active-hidden-controller-diagnostic-admission-v1
purpose: candidate-usb-hidden-controller-perf-active-diagnostic
mode: perf-active
attempt_id: active-hidden-controller-full100-01
compatibility_receipt_sha256: 2853567dd4ecf5f32df4cbbf78894384f0026dc8464e6c52ded2f582401dd5b8
```

`allowed` must be literal true. The eight exact `checks` keys must each be true:
`manual_home_settings_fit`, `onboarding_complete`, `unused_empty_editors`,
`notification_normal_choice`, `observer_audit_and_symbol_proof`,
`helper_reviewed`, `no_external_change`, `no_conflicting_input_or_recording`.
ROOT supplies fresh `device`, `focus`, `selected_ime`, issuance provenance and
integer `not_after_host_wall_ns`; old boot, transport ID, task/window and expiry
values are not reused. Dispatch expiry does not bound an already running test.
The compatibility field is retained supporting provenance; the unchanged driver
does not independently validate it. The driver hashes fit bytes but does not
validate fit schema/observations. ROOT owns their semantic accuracy.

The unchanged driver retains UID11519/app/observer/runner identity checks,
inactive QA task/service/instrumentation guards, original caller/IME/external
state checks, one fresh nonce and one probe/launch rendezvous, no automatic retry,
and durable unknown/terminal receipts. Let the stream drain to a known terminal.
ROOT reconciles endpoint preservation and owned cleanup before releasing USB.
Count actual receipt fields: seven aggregate checks are not fourteen explicit
checks. Semantic registry preservation does not require or imply raw global
registry stdout equality; the preceding3c16 count correction and drift remain
in their original archive.

## Unchanged analysis and custody

[Analysis binding](analysis-binding.json) retains the exact existing decoder,
`analyze_recordings.inspect_attempt`, all metric functions and observer profilea4fd.
Absolute frame gates remain **p95<=0ms and p99<=1000/recordedHz ms**. Existing
missed-fraction, event-proxy, CPU and memory comparison/eligibility rules also
remain unchanged. A single unpaired run cannot establish campaign acceptance.
Decode only actual closed candidate output after ROOT's terminal/drain and
preservation reconciliation; no prior stdout/export hash is substituted.

The prior3c16 full100 result remains commit48d76c5, result SHA
`75cee88cb28cc3750730184383b32757a1098bc60880ae4e13c3a9ec6d37cde6`:
all three p95 gates and navigation p99 failed. Its manifest SHA is
`021334e9c5cc35ead4731bb4bc50a779c8cfcec0fbe6e1614001f59d7c3923d7`.

This supplement's [transfer manifest](evidence/transfer-manifest.json), SHA
`cf0387d5e8cafae0b42084f1f45d9ddc22b597e48ec0848cc598c9c8a17288df`,
binds26 original text artifacts totaling203,832 bytes. All copied bytes verify.
The RD evidence archive at the namespace root is28,413 bytes, SHA
`82e6eb7a8d671f09313def4559ae6742dd42bcebd7994d72c004655e3500b8a0`.
Heavy APK/JAR/mapping inputs remain at their canonical producer paths. Shared
tracked RD files and previous captures/failures were read-only throughout.

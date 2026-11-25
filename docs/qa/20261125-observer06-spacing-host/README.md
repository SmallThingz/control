# Observer06 on spacing QA: host compatibility and ROOT full100 preparation

**The exact retained observer is statically compatible with the actual spacing
APK. No observer rebuild is indicated. Android behavior and performance are
unverified for this pairing.** This lane made no device, ADB, CM, UI, emulator,
build or protected-process calls. Shared RD tracked files were read-only.

| Role | SHA256 | Source / library |
| --- | --- | --- |
| QA, 34,568,537 bytes | `3c16ae6ce82fdf32f9edabd7109ec595a19b82168e43e563530c1dae3ca2baaa` | `01be3f8e1f87b9a7668b64a2ab84df34ff406583` / `d3aced695a49d193f32edfb9abb21236c5147bfc` |
| Retained observer, 836,385 bytes | `06fcdc3421bffbac24b8e434a33c5d3f2c23f0bec83feb21c8e4d9c8d869c03c` | `3d8c0c57e83ab33636f6cac4164e55d814f6aa90` / `e17bec64e38a2d4f1758f993dc1199a57b321a1a` |

The observer's build target remains e4/f233. Root344 is not the actual app build
commit. The candidate's compiled AndroidTest classes and separate two-method
NativeUI fixture are not the selected observer. Host APK hashes identify the
existing installed-observer artifact; this lane did not query current installation.

## Executed compatibility review

The [DEX linkage check](evidence/spacing-link.json) exits0: 2,281 app and 941
observer definitions, zero collisions and zero missing types/methods/fields.
The observed external set contains **56 target-owned types**, no direct
Control/NativeUI implementation types, **52 methods and 15 fields**. Resolution
uses full descriptors and superclass/interface lookup.

Eight original shared JAR hashes match the observer build dependency receipt and
the candidate's freshly read APP/MAIN runtime model roots. All 75 generated keep
types are present in those JARs. The exact compiled candidate keep section equals
the observer's source-bound keep file. Candidate mapping SHA256
`0a087099b9c58c6109a6721193a2e6603d72dd43d6ae9c795c5b1997f5190f0d`
matches the archived compressed bytes and the actual APK's R8 marker.

The existing compiled TypedRetrace reader and R8 9.5.28 were reused without
compilation, a JVM heap cap or a runtime watchdog. Complete incoming/outgoing
mapping review supports **45 explicit typed inverses and 22 combined omitted
identities** (seven abstract interface methods and 15 fields). No unknown
Retracer fallback is accepted as identity proof. The omitted entries retain the
existing original-declaration, exact-keep, flags/storage/no-code and unique-inverse
checks. Reader control receipts were hash-verified, not rerun.

[Final compatibility](evidence/review-02/compatibility.json), SHA256
`baee2972f7e608a684d98de0b1bbec2751d204937c84b797460fc07d8ad5acfb`,
additionally verifies every referenced member's DEX access flags/kind and every
external class's flags/parents against exact903, which completed full100 with
the same observer06. All match. No numeric timing evidence is inferred from this.

Original failures remain intact. The first checker dispatch could not start
because shared RD lacks `scripts/qa_shared_abi.py`; a byte-identical committed
copy was staged in owned scratch. The first identity wrapper then rejected the
reader's version label (`9.5.28`, without the CLI's `R8` prefix) after the reader
had exited0 with no diagnostics. Review02 corrected only that label check.
Its additional raw JVM-versus-DEX integer flag equality check reported ten
differences: six DEX constructor bits, three static methods without JVM final,
and one method widened to public. This is retained as
[strict comparison failure](evidence/review-02/identity.json), not rewritten.
The separate [reconciliation](reconcile-flags.py) proves all ten are also present
in executed903, with unchanged DEX flags, storage/invocation category and parents.
It preserves all 22 omitted-entry restrictions and all 67 symbol identities.

Limits: five exact hidden SDK delegation methods remain unverified, as listed in
the linkage receipt. No invocation-opcode/access-context execution, reflection,
resource/selector semantics, initializer/method-body equivalence, actual IME,
rendering or timing is proved. Prior baseline proof4972 is retained provenance;
no new baseline pairing, campaign binder or recovery acceptance was performed.
The old baseline compiled-configuration gap remains historical and unresolved.

## Prepared ROOT command and guards

RD packet `P=/mnt/downloads/dev/ai/control/.tmp/observer06-spacing-host-review-20261125/full100`.
Use [run-root-only.sh](run-root-only.sh) only after the b13 Java/native owners
have ended their turns and restored owned state. ROOT alone owns USB. No update
or fit script is duplicated here.

Root's separate update/fit packet is commit `541fae6`, RD
`/mnt/downloads/control-usb-spacing-update-fit-prep-20261125-01`; its fit driver
is `6ff0bfaf927b0c0997f336d776c2b5945408817b6af2582ca298b26993427b89`.
Fresh normal-fit evidence is under
`B/spacing-observer06-normal-fit-01`, where
`B=/mnt/downloads/dev/ai/control/.worktree/e4c20fb-final-rd/.tmp/usb-qa-e4-20261124`.
Use its actual new Home/Settings inspection and exact owned-task closure.

The full100 driver has only seven literal/docstring replacements from full903's
driver86fb; **every function AST is identical**. It binds APP3c16/SOURCE01be/LIBd3,
observer06, helper8ad, whole class `dev.aicore.app.phone.qa.ControlPhysicalPerfTest`,
mode `perf-active`, contract `control-physical-perf-v2`, and
external-floating-fresh-v4, 1000x1600/421dpi/rotation0/display0,
bounds [40,300,1040,1900]. It retains both test methods, fixed250ms settling and
301 snapshots. No method filter, cycle cap, alternate mode or new watchdog exists.

| Prepared file | SHA256 |
| --- | --- |
| [run-spacing-full100.py](run-spacing-full100.py) | `20eeeb26f12db5038886c454984ca051aa5e1adf74f752d5b4667990ca8da99f` |
| [full100-profile.json](full100-profile.json) | `9a20d8d70c839757a5d755cd9dffe6307c0addc38847f06bd6fcddacdc62ff23` |

ROOT supplies `SPACING_FIT` and `SPACING_ADMISSION` as its actual new private
absolute JSON paths, mode0600 beneath private nonsymlink parents. No affirmative
fit/admission fixture is supplied. Admission uses
`control-usb-physical-active-spacing-diagnostic-admission-v1`, purpose
`candidate-usb-spacing-perf-active-diagnostic`, mode `perf-active`, attempt ID
`active-spacing-full100-01`, exact driver/profile/fit hashes, fresh device/transport,
focus, selected IME and root-selected integer dispatch expiry. Its eight actual
checks remain: manual Home/Settings fit, completed onboarding, unused empty
editors, normal notification choice, observer audit/symbol proof (including this
spacing supplement), reviewed helper, unchanged external state and no conflicting
input/recording. The driver checks expiry before dispatch; it does not limit the
runtime of an already dispatched workload.

```sh
# ROOT only; set the two variables to actual fresh evidence first.
bash /mnt/downloads/dev/ai/control/.tmp/observer06-spacing-host-review-20261125/full100/run-root-only.sh
```

The existing enginef6f85, reader6ef7 and adapterf07d hashes were reverified. They
retain strict USB/UID11519/app/observer/package-runner bindings, no QA task/service
or active instrumentation, original IME/caller/production/external-activity
checks, exact geometry, private exclusive outputs, one fresh armed nonce,
one probe/launch rendezvous and no automatic retry. Let the native stream drain
to a known terminal; preserve partial/unknown outcomes. The fresh attempt path
must be absent. Never reuse, erase or rename an old attempt to bypass that guard.
ROOT must reconcile actual endpoint checks and owned cleanup before yielding;
an expired cooperative lease does not establish cleanup or availability.

## Performance evidence required

[analysis-binding.json](analysis-binding.json) binds the existing full903
`inspect_attempt` implementation and exact observer profilea4fd without changing
metric functions. That profile's proof4972 remains historical903 identity;
this fresh spacing supplement is separately bound. The new target build fields,
closed raw transcript/export hashes and new attempt ID must accompany analysis.
Decode only after terminal/drain and ROOT's actual preservation reconciliation.
Require both JUnit tests, all100/100/100 cycles, 301 snapshots, complete exports,
zero recorder loss, structural/workload checks, and the fourteen existing
endpoint checks. These are necessary, not performance acceptance.

The prior full903 budget observations were rechecked from the retained result:

| Workload | p95 overrun ms | p99 overrun ms | Existing result |
| --- | ---: | ---: | --- |
| Navigation100 | 34.114171 | 41.058761 | p95 and p99 fail |
| Edit/Undo100 | 7.280563 | 12.423308 | p95 fails |
| Theme/Undo100 | 5.238484 | 12.190758 | p95 fails |

Unchanged limits: **p95 <= 0 ms and p99 <= 1000 / recorded Hz ms**
(16.666666666666668ms in full903 at60Hz). Missed-fraction, logical-event proxy,
memory and CPU comparison rules remain as in the pinned analyzer; the binding
records their formulas and eligibility limits. No new budget or failure waiver
is introduced. A single unpaired attempt cannot verify the five-pair CPU or
whole campaign gates. **New spacing performance budgets have not been measured
or passed.** Full903/F1 failures and original artifacts remain unchanged.

## Reproducibility and custody

Owned cloud worktree: `/dev/shm/control-observer06-spacing-host-v1`.
RD original results: `/mnt/downloads/dev/ai/control/.tmp/observer06-spacing-host-review-20261125`;
the successful reconciliation is under `review-02/`. The public transfer archive
is27,910 bytes, SHA256
`2d2f59405007566033ddfc54b9efddc412f9df5d5781c0f1f5d0c91dc2849f70`.
[Transfer manifest](evidence/transfer-manifest.json) binds23 unchanged original
text receipts/sources. All were checked byte for byte after text transfer.
The temporary native export link was not needed to reconstruct any binary.

[Host controls](host-controls.json) verify the exact existing function bodies,
one valid interface and eight rejected stale/altered profiles without importing
transport modules or calling observe/run/main. Shell syntax was checked only.
The original reader sources are already committed in the referenced F1 archive;
the review helper imports their byte-identical staged copies. `inputs.json`
binds all proof artifacts and records rehash equality after review. All heavy
APKs/JARs/mappings remain at their canonical producer paths.

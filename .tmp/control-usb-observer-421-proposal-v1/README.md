# Pending USB observer proposal

Proposal only. Nothing has been applied, built, installed or admitted. The patch
has three intentionally unresolved Java identifiers: `__USB_WIDTH_PX__`,
`__USB_HEIGHT_PX__`, `__USB_ROTATION__`. It cannot compile as a qualified observer
until root supplies the actual window measurements. No concrete tuple is committed.

The patch targets the two exact **common-v8** source files recorded in
`input-lock.json`, from source `3c81366aded68f7e79932c47a6b25445f1391db1`.
The owner's existing performance worktree still contains historical v7 observer
sources; do not apply this patch to those files. Root's current corresponding
files match the v8 inventory, and `git apply --check` against them passes.

## Smallest observer change

- `ControlPhysicalRunner.FloatingReference`: change only the reference version
  to prospective `external-floating-fresh-v4` and replace the three CM profiles
  with one exact USB tuple `(measured width, measured height, 421, measured
  rotation, 0)`. Retain the exact JSON keys, integer/tag validation and runtime
  equality checks. No generic dimensions, additional rotations or fallback.
- `ControlPhysicalFloatingContractTest`: adapt its existing eleven test methods
  to that one tuple. Keep lifecycle, fresh-task ownership and exception tests;
  retain rejection for coerced numbers/extra keys/invalid tags and add explicit
  rejection of the three CM tuples, panel440dpi, CM464dpi and old v3 references.
- `ControlPhysicalContract.java`, `ControlPhysicalPerfTest.java` and
  `ControlPerfMetrics.java` remain byte-identical. API36, workload-v3, 100 cycles,
  600000ms full-mode idle, callbacks, metric IDs, queue/loss accounting and gates
  stay unchanged. Runner code outside the reference admission change is unchanged.

There is no new observer APK/hash yet. `bf76...`, main app source e4, signed QA
f233 and library e17 remain frozen. This is an observer-only future build in a
separate authorized observer checkout, not an app rebuild.

## Freeze after the actual window is qualified

1. Preserve Pascal's capability receipt, already hash-bound in `input-lock.json`.
   Its 1080x2400 and421dpi describe the display, not floating content. Root fills
   a new copy of `profile.pending.json` from actual retained window evidence:
   logical WindowMetrics and decor size, Activity configuration density,
   rotation/display, launch rectangle, physical bounds and displayed scale.
   Confirm the owned Activity itself uses421dpi. 421dpi is not421dp width; do not
   derive dimensions by rescaling CM or by treating panel size as content size.
   Keep all phone density/orientation settings unchanged.
2. Substitute only the three pending identifiers in a separate concrete patch
   from those observed integer values (positive dimensions within the existing
   geometry parser's five-digit limit; rotation0..3). Freeze only the observed
   rotation. If Activity density is not421, this proposal does not fit that
   observation: retain it pending and review a separate exact proposal.
   Bind the actual evidence path/hash and rendered patch/source hashes before
   observer freeze. Preserve this pending proposal and all historical files.
3. Apply only in the separately authorized observer checkout with matching base
   hashes, then use its normal source/build/test/signing checks. The proposal's
   structural checks are not Java compilation, host JUnit or Android execution.
   Keep the existing scope distinction between source tests and physical fit/IME.

No new runtime profile API or generated resource file is needed. The measured
tuple becomes three literal integers in the existing admission predicate and
independent test constants; density421/display0 remain exact literals. The
existing `controlqa_geometry` syntax and `controlqa_floating` JSON shape suffice.

## Required companion changes after freeze, not included here

- Helper: density421 alone does not change it. Its only dimension allowance is
  width1220 with height1952/1830. Reuse exact3a9... only if the qualified dimensions
  and actual API/root qualification fit; otherwise create a separate helper whose
  bounds predicate admits only the measured size. Keep UID0, exact launch method,
  display0/freeform5, nonce and fresh-task behavior. No density setter is needed.
- Adapter and readers: add only this versioned tuple to `run_interface.py`,
  `analyze_recordings.py:v3_runner` and `check_floating_runner.py`, with focused
  negative tests. Preserve legacy version handling, strict runtime/environment
  checks, callback accounting and performance thresholds.
- Binder/wrapper: bind the new observer source inventory, APK/signer and runner
  hash, prospective transition declaration, helper hash if changed and actual
  USB fixture. The current binder hard-pins the v8 runner; the wrapper hard-pins
  bf76/v3, so a separate reviewed update is required. Preserve dispatch freshness,
  armed-path behavior, original12-slot order, failure records and retry policy.
- Proofs: create new exact-observer baseline/candidate APK linkage and original
  symbol/binder receipts. Existing e4/baseline mapping/source/JAR inputs can be
  reused only where bytes match; accepted bf76 proof is not proof of a new test
  APK. The admission-only edit adds no new app-member call sites.
- Propagate actual new pins/tuple through the USB IME and diagnostic drivers and
  preparation interface, after artifact hashes exist. Never mark qualification
  ready in preparation. CM drivers/bindings and original failures remain history.

Root0 capability remains unverified (observed shell UID2000). Production package
presence does not establish the wrapper's production identity/process/listener
preservation inputs. These are existing unresolved prerequisites, not waived by
this proposal. No CM/USB/RD/ADB operation is part of preparation.

## Local structural validation

`validation.json` records a successful non-applying `git apply --check`, exact
v8 input hashes, only two patch targets, all eleven test names retained, three
unresolved tokens, and unchanged protected source hashes. No build or test run
is claimed. The proposed Java sources are retained only as this small diff;
there are no copied APKs, source trees or new worktrees.

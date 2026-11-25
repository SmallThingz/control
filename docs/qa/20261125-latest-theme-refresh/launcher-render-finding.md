# Launcher render comparison: bounded read-only finding

## Outcome

The failure is real and preserved, but **source and the retained stdout do not identify its pixel-level cause**. Do not label it a proven VectorDrawable cache artifact, a production recoloring defect, or a passing launcher test. No production or test implementation change is proposed before the missing diagnostics are obtained.

The smallest justified next change, if root assigns it, is **diagnostic text on the existing failing assertion**, leaving its exact `actual.sameAs(expected)` predicate and every earlier color/resource assertion intact. No clone-based replacement oracle, pixel tolerance, extra redraw, resource normalization, forced alpha/tint, new protocol phase, output artifact, build, or device operation is justified by this audit.

## Exact failure binding and limits

- Source: `cc1600006a63848e181d57f461f17a88a84996a8`; library: `db2892abaa0568ba314feaa36f6c2c869342e1c7`.
- App SHA256: `1bb625f3dd748a660c657056c81dbf50fbaa0fa3cccd21e95bebf52672f003ad`; test SHA256: `8122fb5a6ea8b0b41df1953a27254feedf6af5f09ebde43a94093d45b259c459`.
- Read and hashed stdout: 44,102 bytes, SHA256 `926cebaaf95490e51c5964b193e5a2bfbd6b22a2b226ebb74fcbfe7c90f3653e`. Both terminal JSON and invocation agree with this binding. Exit code 0 is instrumentation transport completion, not a test pass: stdout reports one test/one failure.
- First failing inner assertion: `Header retains colored launcher artwork`, before theme edits. Prior assertions completed in source order: clickable identity, null ImageView tint/filter, launcher resource ID, and `canonical.sameAs(expected)`. Geometry/MATRIX/centering assertions occur after the failing statement and were not reached here.
- Final instrument result reports `NO_EDIT_ATTEMPTED`, `theme_edit_attempted=false`, zero requested theme recreations, one close request, one destruction, task 37506, cleanup complete, no unowned cleanup debt. Result JSON remains the original held/failure result; endpoint preservation records caller and other endpoints unchanged. No runtime restoration or active-session qualification is inferred.
- Current root `af086090` has byte-identical test, PhoneActivity, and foreground-vector files to cc160. The supplied db289 prepared shared source was read directly. No conclusion is taken from separate manual Home appearance.

## What the source does establish

1. `ControlMajorUiRegressionTest.kt:337–373` obtains the one shown ImageView under the About/product identity action. It renders **that live Drawable** first, then a newly loaded adaptive launcher's foreground, then a separately loaded canonical vector. All three receive a new 96×96 ARGB_8888 software Bitmap/Canvas and bounds `(0,0,96,96)`; original bounds are restored in `finally`.
2. The helper does not draw the ImageView, concatenate its image matrix, or composite the toolbar/background. Therefore the intentional normalized-ink MATRIX fit is not itself applied to the tested bitmap. A fit-versus-FIT_CENTER pixel comparison is not demonstrated by this helper.
3. `PhoneActivity.kt:140` supplies `R.drawable.ic_rc_foreground` and normalized bounds `(34,26,74,82)/108`. `ReverbProductIdentity.kt` loads the supplied resource into a plain ImageView, clears image tint, and clears color filter for Launcher. The tinting branch is Monochrome only. Alignment changes the ImageView matrix, not vector paths or colors.
4. The vector has no top-level tint or alpha override. It uses foreground fill, background fill/stroke cutouts, and an accent stroke; day/night and v31 variants resolve resource/system colors. The canonical/launcher equality establishes that those two freshly obtained reference renderings agree in this run; it does not establish the state of the earlier live Drawable.
5. `mark.imageTintList` and `mark.colorFilter` are ImageView properties. They do not record `mark.drawable.alpha`, the drawable's own filter/state/level/layout direction, its resource context configuration, or the mismatch pixels. The live object also has prior rendering/attachment history that the two reference objects do not.
6. AOSP ImageView applies tint through `Drawable.mutate()` even when the requested tint list is null. VectorDrawable has mutable renderer/cache state and separate hardware/software rendering paths. This is a concrete **state/history asymmetry**, not evidence that caches caused these particular unequal pixels. Setting/restoring bounds is not a complete snapshot/restore of renderer history. The source alone does not predict a mismatch here.

Framework references (read-only source, mechanism guidance; not the device's exact framework binary):
- https://android.googlesource.com/platform/frameworks/base/+/refs/heads/main/core/java/android/widget/ImageView.java (`applyImageTint`, `applyColorFilter`).
- https://raw.githubusercontent.com/aosp-mirror/platform_frameworks_base/master/graphics/java/android/graphics/drawable/VectorDrawable.java (`mutate`, `draw`, cache state).
- https://raw.githubusercontent.com/aosp-mirror/platform_frameworks_base/master/libs/hwui/VectorDrawable.cpp (`Tree::draw`, `drawStaging`, bitmap-cache size and filtering).

## Minimal meaningful diagnostic/regression strategy — not implemented

On failure only, build one bounded assertion message from the **same three bitmaps already rendered**, before their existing recycle-finally block. Preserve `assertTrue(message, actual.sameAs(expected))` exactly and preserve canonical equality, tint/filter checks, and all geometry assertions. Suggested fields:

- actual/expected/canonical pixel SHA256, dimensions/config/color space; use a documented fixed ARGB byte order, not object hashCode;
- actual-versus-expected differing-pixel count and first mismatch `(x,y,actualARGB,expectedARGB)`; optionally compact alpha/nontransparent bounds to distinguish absent/alpha/geometric differences;
- each Drawable class, original bounds and actual test bounds, intrinsic size, alpha, Drawable color-filter class/presence, state array, level, layout direction;
- ImageView imageAlpha, alpha and matrix separately, and mark-context versus Activity-context `uiMode`/density (use public APIs only).

Capture metadata before changing bounds, or clearly label restored/post-render values. Do not draw again, mutate/clone actual, call applyTheme, force state/tint/alpha, or substitute a freshly loaded resource for the live comparison. Those changes could erase the condition under investigation. Keep diagnostics in the existing assertion failure stream; no new wire phase, output file, or protocol contract.

If assigned, the diagnostic formatter can have a focused host test with synthetic equal/different ARGB arrays proving hashes, mismatch count and first coordinate while leaving the tested equality result false for a mismatch. This tests the diagnostic, not Android rendering. Then only root's separately approved actual run can resolve whether the live object differs by color/alpha, geometry, metadata, or rendering history. A cache/fixture correction, if later demonstrated, should retain strict resource/color checks and add a matched render-history regression plus a deliberately altered-artwork negative control. No such cause or runtime acceptance is claimed now.

## Actions

Only this finding and task-local STATUS.json were written. No implementation, repository/index mutation, build, test rerun, device access, backend action, or evidence modification.

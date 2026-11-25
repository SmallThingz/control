# Final frozen upstream 964 snapshot — READY

- Upstream snapshot is exactly `964ca7f7657ae4109965066e36eb09a2ab536fe2`, tree `de2b6c784d6f4fd400601b9f1a34d690f38be3db`. No future main changes are being chased.
- Published candidate `ac0a2d220a868db0372e6f77351917312798da8f`, tree `61c2ed9bc731de15dbdec0560a84db49f1837e64`, merges parents `5949013252bba420ffde68be3215fb3729551add` and that exact 964 snapshot.
- Normal non-force fast-forward/readback on own `codex/control-emerald-library-20261125`; no main writes. Merge had no conflicts or manual old-source overwrite.
- Final Control pin `62e0be8bd7e0f0004c889cdc7c16aa7d1bb931db`, tree `786daaad8c04f784d823551504ae4021bb363ba2`, direct current root `f24e8e93336596a79ebed3a95f9ba962faf7fc85`. ONLY source.json changed.
- All 1,078 fresh-published input hashes/file set verified. Versus root's 594 pin: 17 changed hashes, 1,061 unchanged, no added/removed inputs.
- Upstream's browser four blobs already match exact reviewed 5e. No duplicate cherry-pick: merge preserves them. Versus 964, only five retained canonical-launcher/disclosure/docs/test paths differ, each byte-identical to 594. All other upstream files—including the 21-file 438-to-964 update—are preserved exactly.

## New upstream footer guidance

`NativeMergedActionLayout.asActionFooter()` is the public opt-in for Cancel/confirm
footers. It owns one fixed `ACTION_FOOTER_BOTTOM_PADDING_DP = 6f` visual gap,
excluding host/window insets; `isActionFooter` is publicly readable. Its density
argument overload is internal to the library: app callers use the no-argument
method. Do not add another app bottom padding for the same visual gap. Host safe
insets remain independently owned.

Upstream sheet content avoids adding its old bottom padding when an action footer
already supplies it. Permission dialogs, multi-action Reverb sheets, Quick Tile
editor, applicable request panels, recording/player controls and deletion actions
adopt the shared footer. Ordinary merged/icon groups remain opt-out. The footer
gap is outside pointer content; density configuration recomputes pixels, not font
scale. `trimActionsBottomPaddingDp` remains but is deprecated/unused for these
footers. Latest source also adjusts permission button intrinsic sizing and
retains updated Android regression source. These are preserved upstream changes,
not a new local layout/contrast redesign. Root owns their combined compile/review.

No Android build or tests were run for this merge/pin. Historical launcher6 and
browser7 focused results are retained, not rerun or relabeled as latest Android
validation. Final source/pin checks are in latest964-final-handoff.json. Earlier
sections below are historical provenance and still-valid API/paint guidance;
the above snapshot/commit IDs supersede their prior candidate IDs.

# Disclosure-grain successor — READY

- Published library `5949013252bba420ffde68be3215fb3729551add`, tree `d8e0b051cc568f677276dc42eb0e50066b2c4339`, direct `bd355801fff22c935e6210b6d32254dfff29cb5f`.
- Normal fast-forward push/readback on own `codex/control-emerald-library-20261125`; no main changes.
- Control pin `f455318412d75ce5c447ac4bf2ea5413ef16508e`, tree `140d8addc6588fd2b7299005b9abab56b1da2a15`, direct root `cb0d25706e11ae7d026614dcb265cadd4954975c`.
- Only one library source file (`ReverbBrowserChromeHost.kt`) and only Control `source.json` changed in this successor. Browser/launcher APIs and all other latest features retained.
- Fresh published prepare verified all 1,078 hashes: 1,077 unchanged, exactly the disclosure host changed, no added/removed inputs.
- No Android build/device/test rerun. Narrow whole-file source-equivalence check retained in `disclosure-source-checks.json`; no existing direct disclosure test harness was found, so no implementation-mirroring test was added.
- `disclosure-final-handoff.json` / STATUS.json contain exact paths and hashes. Prior bd355 contract preserved as CONTRACT-bd355.md.

The following provenance/API guidance describes the retained bd355 integration;
its Control parent and library candidate are historical underneath this successor.

# Latest shared UI candidate — source contract

## Exact provenance

- Control parent: `1ce44969fb2333d2e46929f56991a73a66bf8e2f` (root production assembly 5a38).
- Fresh published library main: `43862a04a70d776e1415c5e27046305018ed2e0e`, tree `780a30eb90a5aacebea05f16e797c4ca717f62a6`.
- Fresh Reverb `work/ui-consistency-20261124`: `096faa78aa146a9180ae84bbb79c6b2b0829d762`; native-ui gitlink is exactly that same 43862a0.
- Exact reviewed BrowserPanelTabs fix 5e was absent on main; latest Tabs matched old 5c bytes. The exact four reviewed blobs are reapplied as `3a14f7eb319558fed3dcce9c9bb223fae07a7056` on latest. No later upstream features were replaced by old copies.
- Final library candidate `bd355801fff22c935e6210b6d32254dfff29cb5f`, tree `c2aa6c939b192e53c39a7c719895cfaef117c2c3`, adds only the opt-in launcher adaptation after that browser commit.
- Published/read back at `codex/control-emerald-library-20261125`; main not written. Own library repo/worktree: `library-repo` / `library` beside this contract.
- Final Control pin and all-input verification are recorded in STATUS.json / final-handoff.json. Only source.json changes in Control; no app or build-config edits.

## Actual theme decision, no invented emerald hue

Root clarified the intended existing Reverb decision is AMOLED / noise grain,
not a fixed emerald/green override. `ReverbDesign.theme(context, dark)` resolves
`NativeUiAppearance.Default` through `NativeDefaultColorScheme`. Dark uses pure
black page, neutral 25%-lightness foreground surface scale, background grain 1.0,
foreground grain 0.5 and existing 1dp / 15%-lightness outline. Accents and text
remain Material/system roles; pre-dynamic fallback is Material purple. Light
uses published resource-defined backdrop with the same grain intensities. This
candidate does not force a green hue or force dark mode over app theme choice.

Use the exact resolved theme throughout a window. Raw `NativeColorScheme.resolve`
bypasses the shared default/preset; an unadorned color does not carry grain.
`ReverbDesign.windowTheme(density, resolver, palette)` adapts an already-resolved
palette; no local contrast rewrite is necessary or introduced.

## Foreground coverage: shared owners, including palette rebinds

| Element | Published binding / owner |
| --- | --- |
| Retained shared buttons | Theme buttonPalette and surfacePreset; `NativeForeground.bindButton` for common retained button adaptation |
| Grouped Settings / provider / permission surfaces | Shared group recipe create/bind; `NativeForeground.bindGroup` when rebinding a retained independent group |
| NativeSurface enclosure | `NativeForeground.bindSurface(surface, pageControls, style)`; keep original clipping/shape/state owner |
| Circular / linear progress | `NativeForeground.bindProgress(view, pageControls)`; Reverb browser/loading and several status consumers now forward preset themselves |
| Toggle rows | `NativeForeground.bindToggleRow(view, pageControls)` alongside independent checked/enabled callback binding |
| Menus / ordinary foreground drawable | `NativeForeground.menuColors(pageControls)` / `foregroundBackground` + `bindForegroundBackground` |
| Custom painted enclosure | One `NativeForegroundGrain` per drawing View; bind palette, draw after original fill with same bounds/radius; no global View cache |
| Toolbar actions / page backdrop | Published `NativeThemedToolbarAction`, `NativeToolbarBackground`, and appearance.backdrops recipes |
| Sheets / About / floating surfaces | Published modal factories; About now uses common higher-contrast floating palette/elevation; don't restore old local overrides |
| Glyph/text/icon content | Keep semantic contrast and original launcher colors. Foreground grain is the surface treatment, not an instruction to recolor/raster-noise every glyph. |

Rebind the preset on palette changes and reconstruct metrics-bound components on
window font/density changes as documented. Existing app-owned flat ColorDrawable,
hand-painted fills, document/web content or detached arbitrary Views do not become
grained merely by changing source.json. Do not claim every runtime element checked.
The identified flat-fill gap in `ReverbBrowserChromeControlsScroll` is now
closed by successor 5949013: while disclosure is true it installs one lazily
retained `NativeForeground.foregroundBackground(theme.palette.pageControls,
theme.palette.surface)`; false clears the background to null/transparent. Exact
surface color, disclosure guard/state, sizing, clickability, visibility and all
Undo code remain unchanged. The immutable construction-time theme still owns
palette/metrics; reconstruct with the window theme as before. Hidden background
removes the View callback normally; no new observer, animation, input or overlay
is installed. This source correction is not an actual runtime all-foreground
coverage or visibility pass.

## Home: same colored launcher, larger and centered

Use the existing `ReverbProductTopBar.bind(identity=..., aboutLabel, onAbout, ... )`
(or `ReverbTopBarCenterContent.Product`) so the shared identity action, lifecycle,
input guard, accessibility label and About behavior remain owned by the same host.

```kotlin
val identity = ReverbProductIdentity.Launcher(
    R.drawable.ic_rc_foreground,
    ReverbLauncherArtworkBounds(34f / 108f, 26f / 108f, 74f / 108f, 82f / 108f),
)
```

This opt-in uses Control's exact existing 108x108 canonical foreground vector,
not a new shape or palette. Its foreground fill, background-colored cutouts and
accent strokes are preserved. The declared x34..74/y26..82 bounds contain all
actual fill/stroke ink; the accent/background strokes lie strictly inside them.
Original adaptive launchers remain unchanged for callers omitting artworkBounds.
Do not pass mipmap adaptive-wrapper coordinates as canonical foreground bounds;
Android owns that wrapper's extra inset and mask. Root owns changing the resource
argument; no app resource is modified in this lane.

Shared image binding performs one uniform MATRIX fit and centers the declared
ink. The existing launcher toolbar slot is still centered between safe left/right
insets at 48dp; no global geometry or app-local margin patch. A 40x56 ink rectangle
becomes about 34.286x48dp at that slot versus full-viewport 17.778x24.889dp before
adaptive inset. The source bounds, not an invented visual crop, include stroke;
size changes recalculate the transform. Null bounds and nonintrinsic/unmeasured
fallback retain FIT_CENTER. No tint is applied to Launcher; Monochrome alone
retains its prior palette tint.

The canonical foreground intentionally omits the adaptive icon's separate opaque
background plane while retaining background-colored vector details. It is the
same actual launcher mark. If a backing plate is desired, root must explicitly
choose an existing canonical layered resource; this lane does not invent one.

Visibility caveat: the resource's light/day foreground is dark and its night
foreground is light (API31+ uses system neutral/accent roles). If an app forces an
AMOLED palette while loading a day resource configuration, the original mark may
be low-contrast. Keep the icon resource context consistent with the window theme;
flag the actual appearance rather than overriding its colors or contrast policy.

Reverb's own canonical mark is `ReverbBrandMarkView : NativeLayeredMarkView`, with
resource-owned background/accent/main layers and FillBounds measurement through
its toolbar content action. Control reuses its own canonical resource and the
same centered/action semantics; it does not copy Reverb's R artwork.

## API / build migration

- New optional `Launcher.artworkBounds: ReverbLauncherArtworkBounds? = null`;
  legacy one-argument JVM constructor retained with @JvmOverloads. Generated
  data-class copy/default-copy descriptors change: rebuild consumers together,
  do not substitute just a library JAR under old binaries. No new sealed variant.
- ReverbBottomActionDock now delegates to shared NativeBottomActionDock; public
  action/insets/geometry members remain inherited. Dock intrinsic height includes
  icon/label width correctly, so some wrapping labels can change natural height.
- ReverbDesign now delegates defaults to NativeDefaultColorScheme;
  `ControlTheme.resolve(context,dark,appearance)` is additive. Existing two-arg
  calls retained. Shared status-bar/modal factories now carry the window preset.
- `ReverbApplicationWidgets.actionPair` delegates mergedActions; toolbarIcon
  returns the same public NativeTopBarAction with shared themed implementation.
- Upstream build.gradle adds verifyDefaultAmoledBackground to preBuild, matching
  published Kotlin level0 with packaged #000000 startup resource. Included in
  source.json; no Control build-config edit required by this review.
- Latest source also includes text replacement/retained line-height fixes and
  other reviewed app component features. They are preserved, not selectively
  backported. Full combined Android compilation remains necessary.

## Chromium semantic feedback — available now

- `ReverbBrowserChrome.bindBrowserStatus(message: String, visible: Boolean)`:
  existing retained inline BODY_SMALL status, polite accessibility live region,
  hidden when empty/not visible; source-retirement guard already present. Use this
  for browser startup/unavailable/error status instead of an app-painted Toast or
  extra modal. Engine state/operation identity and localized truthful text remain
  in the browser owner. Clear explicitly when that current operation resolves.
- `ReverbBrowserChrome.bindLoading(value, operation, loading, chromeVisible)`:
  retained semantic progress and operation ID, now binds the same foreground grain
  preset on creation/rebind. It is progress presentation, not start/success proof.
- `ReverbBrowserPanelSettings.showMessage(value)` / `clearMessage(value)`:
  existing polite retained settings feedback; clear checks matching message.
- `ReverbBrowserChromeUndoNotice(context, theme, message, undoLabel, onUndo)`:
  real tab-close Undo only. `attachToContentHost(FrameLayout, bottomObstructionPx)`
  owns margins above dock/insets; `close()` retires input and removes it. Host owns
  expiry and still-valid Undo state. Do not repurpose as passive Chromium failure.
- `ReverbAppFeedbackHostView(context, environment, root, parentScope,
  bindTextAccessibility)` with `display(ReverbFeedbackMessage(message, tone))`,
  `setVisibilityAllowed`, `bindEnvironment`, `close` is the shared general passive
  feedback renderer. Requires the existing `MonotonicFrameClock` in the coroutine
  scope and a real text accessibility lease; it is not a drop-in platform Toast.
  It owns no full-screen action and does not replace Undo. Prefer the existing
  browser inline status where no app-wide feedback host is already integrated.

## Verification and explicit limits

Six focused pure-JVM launcher geometry tests PASS in launcher-checks-01:
canonical Control bounds, asymmetric/non-square ink, density/size resize,
full-bounds ordinary fit, zero/nonintrinsic/subnormal inputs, invalid bounds.
Browser 5e source/test blobs are byte-identical to the already-reviewed commit;
its old seven host tests were not rerun. No Android build, emulator, device,
new runtime acceptance, pixel-fit or accessibility qualification is claimed.
Source freeze, all input hashes and published revision readback are retained
beside this file. Root owns combined app integration and later runtime evidence.

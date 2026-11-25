# Control foreground paint ownership — bounded read-only audit

**One additional concrete shared-component mismatch found:** the joined credential-field group binds fill/border but never binds the shared foreground-grain preset. No additional app-local paint override was identified in the inspected routes. The already-reviewed permission-notice wrapper issue is excluded from the finding count.

## Exact source binding

- Control commit `68cb124d3898deba7b2a726b90e4cdaaed0257b7`, tree `9f3ce3aec354f945b84ac4e30bc542cb6d4aa54e`; this is the checkout observed at audit admission, not a relabeling of the sealed 1bb build.
- Current manifest pins library `db2892abaa0568ba314feaa36f6c2c869342e1c7`. Manifest SHA-256 `80f343bccfa39e02be6469c01f85e1ee1df1fd2dab671a137c26604d4e9890f3`.
- Read library from `/dev/shm/control-emerald-newton-20261125/prepared-published-db2892a`. Verified all **1078** manifest file hashes and the complete build-input file set. Relevant app source files match the frozen Control Git blobs. Per-file hashes and reference-document hashes are in `SOURCE_BINDINGS.json`.
- Read the supplied `FINDING.md` and `SOURCE_REVIEW.json` for permission candidate `6d1fc5bf7848e5390e8d3d2fd257f692e0e70d17`. No reimplementation, duplicate finding or validation claim for that candidate.
- Reconciled against `docs/qa/20261125-latest-theme-refresh/final-route-audit.md`. Its earlier statement that the bounded reconciliation found no remaining concrete blocker does not cover this newly traced joined-field grain omission.

## Finding FG-01 — credential group owns an opaque fill but omits its grain binding

**Reachable route:** Settings → Provider → ChatGPT ID/key or Cloudflare connector/client-token fields, including the same credential forms in first-connection Settings. No credential values were read.

Exact trace (library paths below are relative to `src/main/kotlin/smallthingz/ui/`):

1. App `app/src/main/java/dev/aicore/app/phone/PhoneActivity.kt:1204–1214` creates both credential groups, retains their views and places them in the connection body. `PhoneSettingsConnectionSections.kt:41–56` supplies the shared `CredentialFieldGroup` with the current control theme.
2. Library `common/CredentialFieldGroup.kt:75`, `:90–91`, `:147`, `:198` selects `theme.appearance.joinedFields`, creates its fields/group, and exposes that exact group as its view. There is no additional group surface-preset bind in this owner.
3. `components/NativeJoinedFieldRecipe.kt:38–52` creates a painted `NativeGroupLayout` and calls `NativeJoinedFieldGroup.bindPalette`. Its entire bind at **:80–83** calls `view.setPalette(palette.field, palette.border)` and applies child field palettes, but omits `view.setSurfacePreset(palette.surfacePreset)`.
4. `components/NativeGroupLayout.kt:47–53` starts with a paint fill, `grain = null`, and grain intensity zero. `:179–189` changes fill/border only. The shared grain is installed separately by `setSurfacePreset` at **:198–205**; drawing at `:266–270` paints the fill and then the grain only when present. Thus this specific group remains a flat foreground surface even when the surrounding theme carries foreground grain.
5. The children do not repair the missing underlay: `NativeJoinedFieldRecipe.kt:56–60` deliberately makes joined-field containers transparent. `NativeLabeledTextField.kt:607–608` applies their own preset/style, but `:665` preserves that transparent container fill. `NativeSurface.kt:99–101` scales grain by the painted fill alpha, so these transparent children do not supply the missing opaque group grain.
6. Established sibling binding confirms the ownership split: `components/NativeGroupSurfaceRecipes.kt:61–63` binds the preset **and** fill/border. `NativeDefaultColorScheme.kt:8–20` supplies the shared grain preset; the joined group currently receives its palette but drops the preset step.

**Impact established by source:** the credential group's exposed fill lacks the shared foreground-grain layer. This is distinct from the permission-notice bug: the credential group has the intended palette fill and is a legitimate painted owner, rather than an unbound layout-only black wrapper. Removing the credential group or substituting a transparent palette is not implied. The source owner to hand back is `NativeJoinedFieldGroup.bindPalette`; no app-local palette, contrast, text, layout or API change is called for by this finding. No implementation was made.

**Not established:** visible magnitude on any captured screen, exact affected pixels, comparison with 1bb, or a cause of any prior screenshot guard/contrast observation. No screenshot was opened or collected in this audit.

## Bounded route review

| Route | Paint ownership checked | Disposition beyond FG-01 |
|---|---|---|
| Home / top bar / primary dock / transcript | `PhoneStyle` delegates to Reverb; shared frame uses layout-only hosts; action/button and group recipes bind the surface preset. Transcript cards call `recipe.bind` (`ReverbCommandRecordView.kt:67–72`). | No additional concrete mismatch in the inspected chain. Transparent text/layout hosts are not independent foreground fills. |
| Settings / selectors / app integration rows / onboarding | `ReverbControlScreenSections` groups use recipe binding; `ReverbApplicationWidgets` binds toolbar, switch and selector presets; `NativeUiAppearance` grouped selector binds preset plus palette. Integration list uses the shared bound group. Onboarding detail groups and markers bind their presets. | Credential-group omission above. Existing permission notice wrappers excluded as already fixed in the reviewed candidate. |
| Browser chrome / menus / tabs / Settings / Undo | Shared panel/group recipes; status strip `ReverbBrowserChrome.kt:132–136` binds NoiseDrawable intensity from foreground preset. Tab close backing does likewise in `ReverbBrowserPanelTabs.kt:224–226`. Disclosure uses `NativeForeground.foregroundBackground` (`ReverbBrowserChromeHost.kt:16–23`). | Earlier disclosure closure remains present in exact db289. No new unbound layout-only painted wrapper found in these inspected paths. |
| About / approval / help / chooser / permission dialogs | Shared modal primitives; About repository/error groups bind preset before palette (`ReverbAboutContentView.kt:382–383`, `:520–521`). Floating panels and permission-dialog surfaces bind foreground grain; buttons use their semantic palettes/presets. | No additional concrete mismatch in the inspected chain. |
| Request Activity / retained overlay | App constructs shared request panels with the themed context; retained overlay reconstructs content on appearance changes (`AgentRequestActivity.kt:180–194`). `ReverbRequestPanel` uses layout-only body/scroll hosts under `NativeFloatingPanelSurface`, whose grain follows its palette preset. | Earlier retained-overlay source closure remains intact. No additional unbound inner painted owner found. |

The direct app-source scan for custom paint/background assignments did not reveal an app-local `NativeGroupLayout`, opaque `ColorDrawable`, `GradientDrawable`, custom Paint or `setBackgroundColor` enclosure on these routes. The audit followed actual shared constructors/binds rather than treating every generic library constructor as a Control-visible defect.

## Explicit exclusions and limits

- Browser fullscreen's black `ReverbBrowserPanelFullscreen.kt:11` is explicitly a renderer-owned media slot. Website/media pixels, tab thumbnails and external app icons are content/artwork, not a new app foreground-grain defect. No private web/page content, rendered tabs, credentials or media were accessed.
- Canonical launcher artwork, glyph strokes, dividers, progress indicators and semantic text colors are not independently recolored by this audit. No contrast-policy, color or grain-intensity redesign is proposed.
- Android permission screens, notifications, document/credential pickers and other external platform surfaces retain platform ownership.
- This is a bounded static audit, not exhaustive pixel coverage, rendering validation, a full upstream review, accessibility certification or a runtime pass. No tests, compiler, build, device, browser, network/publication, source edits or index mutations were performed. Only files in this task's audit directory were written.

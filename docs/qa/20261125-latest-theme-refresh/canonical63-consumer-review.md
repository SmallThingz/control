# Canonical UI consumer theme review

**No required Control callsite or resource change was identified in the reviewed default/resolver/window-theme/Light–Dark–System migration scope.** Current Control already selects Reverb's shared appearance and inherits its host resources. Adopting canonical UI 63aeb4e can retain these consumer paths. The source pin/preparation and artwork migration belong to Newton's separate review; this conclusion does not certify those other APIs or a complete drop-in build.

No implementation is included. In particular, there is no basis here for app-local palette values, extra Light darkening, a new contrast adjustment, or replacing Control's appearance lifecycle with Reverb's preview lifecycle.

## Independently bound sources

| Input | Exact commit | Tree / binding |
| --- | --- | --- |
| Canonical UI checkout | `63aeb4e807498285bf1921f78681e3eed6aef999` | `8b813ac37feefbfcdf475158945fe23b0d8a08f5` |
| Control reviewed application | `6ea0f8583da8cd51c85c22ee3eac1df2fb0cb80a` | `ac3f79ff82c8dd79d550b4fcbac508bd7ef13221` |
| Observed Control root | `3604e39a5846159902ac427f641760d5fb5abc28` | `555ac799e5a06bea9614c34f765c80a05af657fd` |
| Existing Control UI pin | `0ce5fe9788f903463519e1cee60250148282db12` | `60d74a41dab688e99b0117f024b261949e4457f8` |
| Reverb reference, available locally | `69ddb00c50d7e8d3814739cd636aed31cfa5a131` | `59799537defe0a66e9149f37c43234b4a3efd370` |

Canonical checkout `/dev/shm/control-canonical-next-ui-20261125/canonical-source` HEAD and tree were checked before use and rechecked during binding. Reverb was read by immutable commit from `/dev/shm/control-canonical-next-ui-20261125/reverb-checkpoint.git`; that bare repository has no HEAD branch but its local FETCH_HEAD resolves to exact 69ddb. No fetch was performed. User reports canonical publication as main27322; this lane does not independently assert remote branch state.

Control `app/src/main` is the identical Git tree `b5c7cb8ce0b38f4fc4d78ea3903096838e15325b` at 6ea and root3604. All inspected Control and canonical working files match their exact committed blobs. `bindings.json` records 34 source files with SHA256, Git object IDs, and line anchors; it also records bounded comparisons with the old 0ce UI source.

## Consumer decisions, with source proof

Paths in this section are relative to the named repository. Line numbers bind to the commits above.

| Consumer boundary | Source proof | Required Control delta |
| --- | --- | --- |
| Default appearance and palette | Control `app/src/main/java/dev/aicore/app/phone/PhoneStyle.kt:22–31` takes `ReverbDesign.appearance`, resolves it using the selected Boolean mode, and passes the resulting palette into `ReverbDesign.windowTheme`. UI `src/main/kotlin/smallthingz/ui/reverb/ReverbDesign.kt:17–19,47–64` inherits `NativeUiAppearance.Default`, changing only its compact-toolbar recipe, and retains the supplied window palette. | None. Preserve these shared resolution calls. |
| Light/dark defaults | UI `src/main/kotlin/smallthingz/ui/components/NativeUiAppearance.kt:22–24,127–132` selects `NativeDefaultColorScheme`. That resolver at `NativeDefaultColorScheme.kt:12–21` uses AMOLED for Dark and the qualified shared background/surface resource plus shared grain for Light. | None. No app resolver override is present in the inspected paths. |
| Main host resource | Control `app/src/main/AndroidManifest.xml:74–80` selects `Theme.RC`; `app/src/main/res/values/styles.xml:2–4` inherits `ReverbHostTheme` with only action-mode overlay policy. UI `src/main/res/values/reverb_host_themes.xml:4–7` and `values-night/reverb_host_themes.xml:3–6` resolve the same shared Light/AMOLED background resources as the palette. | None. Keep the existing alias and parent. |
| New fixed host themes | UI `src/main/res/values/native_default_host_themes.xml:3–8` adds mode-specific `NativeDefaultLightHostTheme` and `NativeDefaultAmoledHostTheme`. Existing `ReverbHostTheme` remains available with day/night variants. | None. These additions do not require migrating a consumer already wrapping its resource configuration and using the retained Reverb parent. Switching a manifest unconditionally to one fixed host theme would lose the current day/night selection. |
| Light/Dark/System setting | Control `PhoneStyle.kt:103–130` keeps persisted enum names, computes Light=false / Dark=true / System=night-mask, and wraps explicit modes before Activity initialization. `PhoneActivity.kt:245` calls that wrapper in `attachBaseContext`; theme Apply recreates at `1552–1560`. UI `NativeThemeSelector.kt:15–16` retains SYSTEM/LIGHT/DARK. | None. Keep existing preferences and settings transaction. |
| Settings selector API | Control `PhoneActivity.kt:909–913,926–936` already uses `appearance.settingsSelectors.createThemeSelector` and binds shared settings controls. `2517` closes the selector. This matches UI README `714–717` and the settings guidance. | None. No constructor migration is needed here. |
| Frame, window and bars | Control `PhoneActivity.kt:265–278` resolves Reverb theme/environment with `style.dark` and calls the shared frame's `bindWindow`. UI `ReverbControlScreenFrame.kt:66–72,125–131` owns the page backdrop, force-dark exclusion, status protection, transparent bars and selected-mode navigation icons. | None. Retain shared ownership; no app window paint override. |
| Request Activity/dialog/overlay | Control `AgentRequestActivity.kt:44,61–71,132,190` supplies wrapped/current appearance to `PhoneStyle` and shared request content. `app/src/main/res/values/agent_requests.xml:13` inherits `ReverbRequestHostTheme`; UI `values/reverb_host_themes.xml:8–14` retains transparent/translucent/no-preview request hosting. | None. Do not replace this distinct request host with an opaque generic host. |

The relevant resolver, `NativeUiAppearance`, Reverb design/environment, selector, existing Reverb host styles and three qualified Light color resource files are byte-identical between Control's existing 0ce UI pin and canonical 63aeb4e. The generic fixed host-theme file is newly added. These exact comparisons strengthen the conclusion that no new consumer callsite/resource migration is required for this slice; they are not a comparison of every shared file.

The shared Light resource is `#F3EDF4` in `src/main/res/values/native_default_light_colors.xml:3`, `system_neutral2_50` in `values-v31/native_default_light_colors.xml:3`, and `system_background_light` in `values-v34/native_default_light_colors.xml:3`. It has no night-qualified replacement in these definitions, so explicit Light resolution does not accidentally select a Dark backdrop. The AMOLED startup resource is generated by shared `build.gradle:47–69` from `NativeDarkSurfaces.kt:12`; this is library-owned resource generation, not a missing Control alias to fill locally. Build preparation remains Newton's scope.

## Reverb comparison and startup boundary

Reverb 69ddb uses a different mode-publication mechanism: `app/src/main/java/app/smallthingz/reverb/MainActivity.kt:84–91` installs its splash and selects a fixed Light/Dark host theme before `super.onCreate`; `231–250` changes the platform theme and rebinds the shared resolved palette for preview. Its `app/src/main/res/values/themes.xml:8–16` uses the same shared Light and AMOLED backdrop resources. Control instead wraps its resource configuration in `attachBaseContext` and recreates after a committed theme change. Both source paths select a platform host consistent with their chosen runtime mode. Reverb's preview implementation is not evidence that Control requires duplicate `setTheme` calls or new fixed-mode aliases.

Control's manifest has no separate splash theme, `installSplashScreen` call, or splash-background override in the searched main/UI-QA source. Reverb does: manifest `44`, `values/themes.xml:26–30`, and `values-v31/themes.xml:3–12`. This difference is recorded, not converted into an artwork/splash redesign request. Android's pre-Activity starting surface is a different boundary from the wrapped Activity's resolved palette; this read cannot prove that a saved explicit Light/Dark choice opposite the OS mode matches the physical starting splash. That physical opposite-OS result remains unresolved under the shared owner's existing scope. Merely adding a post-launch `setTheme` call would not constitute proof that the earlier starting surface matches.

The supplied upstream 16-focused-PASS report was not run or independently reproduced by this lane. The source of UI `NativeDefaultBackdropTest.kt:19–34,37–58` checks resource/palette agreement and explicit Light resolution under night resources; it does not itself demonstrate a real Control cold-launch splash. Existing Control `PhoneThemeTest.kt:10–37` describes mode-selection coverage and was read only, not executed.

## Guidance caveat and limits

A narrow documentation inconsistency is relevant to avoiding a local paint fork: canonical README `319–332` still describes 4% Light RGB darkening, while `docs/appearance-controls.md:20–38` and actual `NativeDefaultColorScheme.kt:18–20` use the qualified shared resource. Follow the actual resolver and current appearance-controls guidance; do not add 4% darkening to Control. This is not a Control source defect or an app patch recommendation, and no shared docs were edited.

Source-only consumer compatibility review. No compilation, tests, lint rerun, device/screenshot inspection, network, publication, source-pin change, index/main mutation, or implementation. No speculative contrast change. Manifest/artwork API completeness, actual rendering and OS-opposite splash acceptance remain outside this lane; no new acceptance gate or runtime pass is claimed. Prior lint triage remains untouched.

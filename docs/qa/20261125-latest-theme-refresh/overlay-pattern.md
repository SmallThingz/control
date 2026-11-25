# Retained request overlay: established appearance pattern

Read-only source assessment. No implementation, tests, build, device, request response or window operation. Palette means published AMOLED/grain/Material roles, not a contrast or hue change.

## Existing decisions and exact boundaries

1. Published `docs/appearance-controls.md:3–13` says retain Views for palette-only changes and call their palette binds. For font/display changes obtain current Density and font resolver; recreate components whose changed metrics are constructor-bound, preserving host selection/draft state.
2. Reverb app commit096faa uses retained `NativeActivityContentView.kt:224` permission modal `bindEnvironment(environment)`. Its `nativeui/ReverbSheetAppearance.kt:15` delegates to shared `NativeActionSheet.bindReverbTheme`. Shared `ReverbSheetAppearance.kt:23` updates sheet style and status-bar appearance. This is an existing API for that sheet; it is **not** a generic bind operation on every View.
3. Reverb's `NativeLibraryRenamePresentation.kt:45` stores the new environment, then binds its specific `ReverbInlineRecordingRename` through the existing `view.bind(environment, state.name, state.error, state.isRenaming)` API. Its owner survives presentation updates. This illustrates separation of semantic operation state and appearance, not permission to reuse its editor protocol for request overlays.
4. Current shared `ReverbRequestPanel` has private constructor `theme`, constructor-built text/buttons/layout and only public `view` plus `close()`. It has **no palette/typography/theme bind API**. `NativeForeground.bindSurface` alone would update only enclosure; it would leave nested labels, merged actions, button palettes and constructor metrics stale. Do not use that as a complete propagation fix.

## Actual Control gap

`AgentRequestOverlay` (`AgentRequestActivity.kt:116–118`) wraps the application context and creates the panel once. `AgentRequests.kt:49–53` configuration callback refreshes notification labels; `reconcileSettings():218` checks enabled/overlay permission/unlock, not appearance. Periodic monitoring therefore does not rebind this retained panel. A system-night or committed Control mode change while that overlay survives can leave its original resolved theme. This is source-level coverage, not observed unreadability or measured contrast.

## Options root can choose

**Existing API, app-owned presentation reconstruction:** create a fresh `PhoneTheme.wrap` context and `PhoneStyle` for a replacement `ReverbRequestPanel`, while keeping the already-authorized pending request/store entry, response token, owner and expiry. This follows the documented reconstruction fallback where no bind API exists; it is not an established automatic request-overlay recreation implementation in Reverb. It needs a narrow host lifecycle change and focused review, rather than calling a nonexistent shared bind method.

The retained semantic state must remain outside the panel. Reuse the pending request identity and original token only after checking it still exists, is current, enabled, unexpired, unlocked and legitimately deliverable. Do not call `executeFresh`/`store.show` to repaint: those own creation receipts, scheduling and delivery. `AgentRequests.resolve` already revalidates current owner/token/surface. Preserve those checks and original expiry/notification route.

`ReverbRequestPanel.close()` cancels/retire buttons without invoking response callbacks; detachment cancels current touch. `AgentRequestOverlay.close()` closes entry motion and removes its window before closing the panel. A future replacement must retire old input before new input, avoid simultaneous active presentations, preserve known/unknown removal outcomes, and avoid converting a presentation change into an answered/cancelled request. Current `close()` uses `runCatching` for removal, so blindly stacking a new overlay after an unobserved failed removal would be an unsafe implementation choice. Root should choose explicit handling rather than assuming removal success. This is an implementation constraint, not a claim such replacement currently exists.

**Shared palette-bind API addition:** the library owner could instead add an explicit complete `ReverbRequestPanel.bindTheme` contract, retaining request semantics and replacing/rebinding all affected child typography, palettes, enclosure and metrics. That would follow the existing shared retained-bind approach but is a new API, not presently available. It requires library ownership and validation. It is larger than a pin-only migration.

For either approach, use new resolved shared appearance as-is; no custom text colors, shaders, icon recoloring or changed auth/permission policy. Do not extend the nonfocusable overlay to require focus: the shared panel explicitly supports NOT_FOCUSABLE windows with attached/visible/obscuration guards. Notification-tap `AgentRequestActivity` is a separate Activity-created dialog; ordinary Android recreation is distinct from the retained application-context overlay.

## Scope decision

There is no exact existing Reverb overlay-retheme API that can simply be called today. Root can choose a tightly owned presentation reconstruction or ask the shared owner for a complete bind contract. No contrast/visibility fix is made by this review. If visual treatment beyond the exact existing Reverb palette is desired, report to the user before changing it. Pending theme/permission revocation and unknown window lifecycle should continue to hold rather than reopening a hidden/retired request.

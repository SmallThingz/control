# Final439 onboarding focus — bounded source finding

**The source proves that Continue refuses activation without window focus or
while a notification request is outstanding. It does not prove why QA task
8818 was unfocused or why the external `ui/snapshot` was empty.** No onboarding
path reviewed here makes the Activity window nonfocusable, and the Continue
node's presence predicate does not test window focus or enabled state. Do not
classify the empty snapshot as expected security behavior or as a confirmed
accessibility defect on this evidence alone.

This review binds final QA `43960d5946cdb8fbf075b6f62ca3d0ebb3fa34d2e2a61f1dce95595416243628`
to Control `67361ac238073f0810562f89a7963f65b5189846` and NativeUI
`b264272fba049b51ff157d997f3599c96a60fcba`. Root reported task 8818
`focused:false`, an empty snapshot and a visible oversized Continue. Those are
root observations, not newly collected facts or proof that the notification
prompt owned focus at that instant. No CM/RD access, build, code edit, permission
grant, input, source-test execution or payload replay occurred.

## The normal prompt and admission path

Line references below are to the pinned source revisions, not a new APK.

1. `PhoneActivity.kt:249–252` selects onboarding when its completion preference
   is false. `onResume` at 2355–2381 and focus gain at 2258–2270 call
   `requestFirstRunNotifications`. The request requires onboarding, Android 33+,
   foreground/window focus, no outstanding notification request and no active
   session/restore (`1587–1590`, `1605–1611`). A nonready initial resume does not
   consume the attempt: `PhonePermissions.kt:70–71` short-circuits on readiness.
2. `BridgeAvailabilityService.kt:594–599` persists the notification-attempt bit
   before returning true; an already granted permission or prior attempt returns
   false. `PhoneActivity.kt:1614–1624` sets `requestingNotifications=true`, renders,
   then calls platform `requestPermissions(POST_NOTIFICATIONS, ...)`. It creates
   no custom notification dialog/window. A launch exception clears the bit in
   memory and renders an unavailable message.
3. Rendering passes `!requestingNotifications` as Continue admission
   (`PhoneActivity.kt:1592–1597`, `PhonePermissions.kt:38–40`). The shared screen
   binds that value to the button (`ReverbPermissionOnboarding.kt:186–190`).
   The result callback clears `requestingNotifications` and renders regardless
   of grant/denial (`PhoneActivity.kt:2312–2315`); returning focus also renders.
   The persisted attempt bit prevents automatic repeated prompting.
4. Even when Continue is enabled, the shared callback requires attached, shown,
   focused and admitted input (`ReverbPermissionOnboarding.kt:153–156`,
   `ReverbInformationContent.kt:114–116`). Control then independently requires
   foreground, window focus, no outstanding request and the onboarding route
   (`PhoneActivity.kt:1600–1603`). Focus loss cancels pending input
   (`ReverbPermissionOnboarding.kt:203–205`, `ReverbInformationInput.kt:7–24`).

Thus, **if another window owns focus during the notification request, refusing
Continue is the intended admission result**. The source does not establish
that condition for task 8818. A visible/enabled Continue after the callback is
also not evidence of current window focus: the render admission value excludes
focus, while both activation callbacks include it. Keep these guards; neither
granting a permission nor relaxing focus checks is a justified remedy here.

## Window flags do not explain the observation

`PhoneActivity` and its onboarding adapter contain no `FLAG_NOT_FOCUSABLE` or
`FLAG_ALT_FOCUSABLE_IM` mutation. The normal manifest selects `PhoneActivity`
with `adjustResize`; the QA manifest changes the application label and enables
shell profiling, without a replacement Activity/window policy. `Theme.RC` and
both pinned `ReverbHostTheme` variants add no nonfocusable policy.

`ReverbControlScreenFrame.bindWindow:101–105` sets system-bar appearance;
`NativeStatusBarProtection.applyWindowAppearance:31–33` changes icon appearance.
Neither changes focusability. Control's `updateWindowProtection:1825–1829`
toggles only `FLAG_SECURE` for paused/sensitive credential state. It does not
implement an onboarding focus lock. The source review cannot infer the actual
runtime flag word or platform focus owner from those declarations.

## Node presence is separate from action permission

The onboarding screen and touch wrapper use `IMPORTANT_FOR_ACCESSIBILITY_NO`
on the containers; the actual Continue button uses `YES`, installs a merged
accessibility delegate and enables standalone accessibility
(`ReverbPermissionOnboarding.kt:179–183`, `NativeButtonTouchTarget.kt:19–24`,
`NativeMaterialButtonView.kt:180–199`). The normal default input policy has no
custom input root (`NativeMaterialButtonInput.kt:25–31`).

The standalone node predicate checks exposure, attachment, shown/window-visible
state, transparent ancestors and a nonempty global visible rectangle
(`MergedRowAccessibility.kt:192–207`, `232`). It checks **neither window focus
nor enabled state**. Enabled state is published separately and controls actions
(`279–302`, `309–332`). `NativeMaterialButtonView.kt:359–361` returns no node only
when that presence predicate fails. `info.isFocused` at line 286 concerns the
host view's input focus; it must not be substituted for the task/window sample.

Consequently, `focused:false` alone is not a source-level explanation for
an absent Continue node or an empty external snapshot. This review has neither
the snapshot collector's selected-window/read result nor simultaneous runtime
node geometry/exposure, so it cannot assign the empty result to Control,
NativeUI, the platform, a collector filter or prompt timing. The visible
oversized button does not supply those missing facts.

The separate layout path (`ReverbOnboardingScreenLayout.kt:35–50`) computes the
page height from measured footer height and does not branch on focus or
notification state. The layout fix owned by Boole/Kuhn remains a separate task;
this finding neither substitutes for its validation nor establishes a runtime
accessibility fix.

## Source verification

[source-bindings.json](source-bindings.json) records SHA-256 values for **20**
reviewed Git blobs. All **13 NativeUI files** match the frozen Control dependency
manifest; all 20 inspected working files matched those blobs at review time.
The existing `PhoneSettingsDraftTest.kt:290–303` covers prompt-attempt consumption
and no repeat prompt after return; it was read, not run, and does not test window
focus or accessibility snapshots. No new test pass or production acceptance is
claimed.

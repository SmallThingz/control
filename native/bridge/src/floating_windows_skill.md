---
name: floating-windows
description: Prefer supported Android floating windows when opening app UI on a phone, especially while someone is using it.
---

# Open Android app UI in a floating window

When opening authorized Android app UI, prefer a supported floating launch to preserve the phone's current task. For fixture-only tests, use an app-owned, nonfocusable virtual display if it has been verified to leave primary focus undisturbed. Use the `ui-testing` skill for test scope and evidence.

1. Check the active operator and coordinate a handoff before taking focus or sending input. If using CM, check its mode first. Use the shared phone topic and a short claim when available. An available claim does not establish that the screen is idle. Check the foreground activity, tasks, display and keyboard. Preserve existing windows and playback. Defer if opening the window or sending input would interfere with typing, recording, playback controls or another operator's work.
2. Prefer a direct floating launch using a supported manufacturer action or a qualified native freeform launch route. Check support for this device, OS build, display, app and activity. OEM support and app compatibility vary. Reserve fullscreen-to-floating conversion for tests of that transition because it can disturb existing tasks. Reuse a floating window only when its reuse is authorized and it belongs to this task. [AOSP multi-window support](https://source.android.com/docs/core/display/multi-window) · [Android activity compatibility](https://developer.android.com/develop/ui/views/layout/support-multi-window-mode)
3. Verify the actual activity, task, display, windowing mode, visible bounds and focus before input. Check the IME owner for text entry. A launch receipt or a small-looking screenshot alone cannot verify a floating launch. Floating windows share the display and can take focus and the keyboard, obscure controls or move other windows. Use unobstructed bounds and check the current target again before input. If the live state differs or a receipt is missing, reconcile it before retrying.
4. Close or return only the window owned by this task with its normal window controls. Check the previous task, focus and keyboard state where observable, and report any changes. If using a shared claim, release it after relevant jobs finish and process output is drained.
5. If a supported floating route is unavailable, use a verified isolated fixture or defer the app-open check. A fullscreen test needs a task-specific reason and the active operator's handoff. Keep device windowing settings as configured. Use authorized window controls and leave protected capture, SystemUI and permission surfaces to the user.

## Qualify a new launch route

Use an owned disposable activity and agree on its cleanup before launching. Record the foreground task, mode, bounds, focus and IME. Confirm the fixture has no existing task unless the existing task is positively owned and approved for reuse. Launch once. Verify the intended visible floating task, its bounds, focus and IME, and the state of the prior task. If the launch goes fullscreen or the target is uncertain, stop input and reconcile. Use the agreed cleanup only for the positively identified task. Record the device, OS build, exact activity, invocation and observed limits after verifying cleanup and return state.

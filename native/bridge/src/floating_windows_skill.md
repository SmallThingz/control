---
name: floating-windows
description: Control an existing Android app window or open a supported floating or verified isolated window.
---

# Use Android app windows without interrupting the phone

Inspect and control an eligible existing window when it already contains the target. When opening authorized app UI, use a verified isolated virtual display where it fits the task, or a supported direct floating launch. Use the `ui-testing` skill for test scope and evidence.

1. Check the active operator and coordinate a handoff before taking focus or sending input. If using CM, check its mode first. Use the shared phone topic and a short claim when available. An available claim does not establish that the screen is idle. Check the foreground activity, tasks, display and keyboard. Preserve existing windows and playback. Defer if opening the window or sending input would interfere with typing, recording, playback controls or another operator's work.
2. If a new window is needed on the primary display, use a supported manufacturer action or a qualified direct freeform launch. Check support for the device, OS build, display, app and activity. Reuse and close an owned window only within this task’s authorization. [AOSP multi-window support](https://source.android.com/docs/core/display/multi-window) · [Android activity compatibility](https://developer.android.com/develop/ui/views/layout/support-multi-window-mode)
3. Verify the activity, task, display, actual mode, visibility and focus before input. Use semantic window actions for eligible existing windows. For authorized coordinate input, verify the exact current input frame and transform. Check the keyboard owner before sending text.
4. Close or return only the window owned by this task with its normal window controls. Check the previous task, focus and keyboard state where observable, and report any changes. If using a shared claim, release it after relevant jobs finish and process output is drained.
5. If neither isolated nor direct floating launch is verified, defer the app-open check. A fullscreen test requires explicit task-specific authorization and a current operator handoff. Keep device windowing settings as configured and leave protected capture, SystemUI and permission surfaces to the user.

## Control a selected window

Use an active, explicitly granted App control session. CM calls in the same conversation can use different native MCP sessions. Keep both initial reference proofs private and send them explicitly.

1. Call `ui/windows` with `{"ref_continuation":true,"receipt_continuation":true}`. Keep the initial reply’s `id` and `ref_proof`. Use its separate receipt proof to read the terminal job, then identify the eligible window by package, display and `window_ref`.
2. Call `ui/snapshot` with the chosen `window_ref`, `snapshot_id` set to the **initial windows job ID**, its original `ref_proof`, and `ref_continuation:true` plus `receipt_continuation:true`. Keep this new initial snapshot reply’s `id` and `ref_proof`. Read the terminal job to see which node refs and actions were advertised.
3. Send one `ui/click` with the chosen node `ref`, `snapshot_id` set to the **initial snapshot job ID**, that snapshot’s original `ref_proof`, and `receipt_continuation:true`. Read the receipt and verify the effect before another action. Later `job` replies do not repeat the reference proofs.

On this path, clicks dispatch Android Accessibility node actions. A moved or resized window can retain its identity. Control still rechecks the display, visible window, node, action and authority. Obtain fresh references after a change to the target or control, or after a claimed mutation. `press_enter` requires the target window and editable control to already have input focus. If a dispatch is reported as `unknown`, inspect the outcome before deciding whether any new action is appropriate.

## Qualify an isolated display

Use a display you are authorized to allocate and release. Before relying on it for input, verify that the owned activity actually renders on that display, one owned input changes its expected state, and primary task, focus and keyboard stay undisturbed. Verify release and cleanup separately. Allocation or an accepted activity launch alone leaves render and input unverified.

## Qualify a new floating launch route

Use an owned disposable activity and agree on its cleanup before launching. Record the foreground task, mode, bounds, focus and IME. Confirm the fixture has no existing task unless the existing task is positively owned and approved for reuse. Launch once. Verify the intended visible floating task, its bounds, focus and IME, and the state of the prior task. If the launch goes fullscreen or the target is uncertain, stop input and reconcile. Use the agreed cleanup only for the positively identified task. Record the device, OS build, exact activity, invocation and observed limits after verifying cleanup and return state.

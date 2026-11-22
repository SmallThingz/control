---
name: ui-testing
description: Test Android UI changes on an authorized app or QA fixture.
---

# Android UI testing

1. State the screen, expected behavior, and allowed test actions. Use a dedicated QA fixture and test account when the app provides them.
2. Verify the current device, display, task, window and focus. For an eligible existing app window, use the semantic `ui/windows` → targeted `ui/snapshot` → node action sequence in `floating-windows`. Retain each initial job ID and its private reference proof, separately from receipt proofs.
3. Exercise one interaction at a time. Verify the fixture’s resulting state and whether original focus and unrelated windows stayed unchanged. Record semantic, coordinate, rendering and input evidence separately. Reconcile an `unknown` result before issuing another action.
4. Prefer an isolated virtual display for suitable fixtures after verifying actual render, owned input and preservation of primary focus. Use a supported direct floating launch when appropriate and coordinate with the active operator. Keep allocation, accepted launch, rendered result, actual input and cleanup as separate checks. Capture only authorized nonsecure test windows.
5. Close or release only the fixture window or display you own. Preserve any later user focus or geometry change, and leave a user-hidden fixture closed. Ask before actions that send data, purchase items, erase data, or change device settings.

This skill is a starting point. Edit it for the app and QA runner you use.

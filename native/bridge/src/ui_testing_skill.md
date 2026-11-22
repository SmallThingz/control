---
name: ui-testing
description: Test Android UI changes on an authorized app or QA fixture.
---

# Android UI testing

1. State the screen, expected behavior, and allowed test actions. Use a dedicated QA fixture and test account when the app provides them.
2. Observe the current target before acting. Check the device, screen, orientation, and current UI. Use a fresh screenshot or hierarchy to locate controls.
3. Exercise one interaction at a time. Verify the resulting UI state before continuing. Save evidence of the observed result and distinguish a skipped check from a passed check.
4. When an isolated app-owned virtual display has been verified to leave primary focus unchanged, use it for fixture tests. Capture nonsecure test windows and use fixture-owned input. Follow the `floating-windows` skill for app UI on a phone and prefer a supported floating launch. Coordinate with the active operator for real Activity, system dialog, keyboard, Accessibility, and focus tests when isolation has not been demonstrated.
5. Leave the test app in a known state and restore the original task if the test changed it. Ask before actions that send data, purchase items, erase data, or change device settings.

This skill is a starting point. Edit it for the app and QA runner you use.

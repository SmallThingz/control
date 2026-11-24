# Explicit F1 target with the retained lookup observer

`usb-v4-f1-observer-profile.json` registers actual proof9c378 for signed F1
e047/fa370c/a0e6 with the existing observer9b. Observer build provenance remains
adff/e17/e4/f233 and audit3a8. The target identity supplied to `inspect_attempt`
remains e047/fa370c/a0e6; it must not be substituted into observer build fields.

Pass an explicit `observer_profile={path,sha256}` descriptor naming this profile,
SHA256308e4dee297d50ecf97226dd3fc43fb08bafc9f1140385a3fdeb31ac4a792d06,
and intended geometry `1000x1600@0`. The exact literal and selected-observer
receipt checks identify reviewed bindings. They do not replay the proof or
independently establish candidate/proof association; that remains upstream.

The old a78 and9b/f233 profiles are unchanged. Metrics, recorder accounting,
absolute deadlines, campaign schedules and insufficiency verdicts are unchanged.
Five hidden SDK methods and the original baseline configuration gap remain.
New composite06fc is not accepted by this profile.

Eight focused synthetic controls pass; evidence and the preserved initial
test-only failure are under `.tmp/control-usb-f1-diagnostic/analyzer-controls-*`.
Driver23 controls are retained separately. No actual capture was reanalyzed.

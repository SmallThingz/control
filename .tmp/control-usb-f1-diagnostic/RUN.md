# Root-only F1 diagnostic invocation

Static files were transferred and independently hashed on RD. This document
does not execute a command or authorize a device operation. Target is exact
e047/fa370c/a0e6; observer remains9b/adff/e17, helper8ad, v4
1000x1600/421dpi/rotation0/display0. New composite06fc is not admitted.

After root's actual F1 Home/Settings observation, owned-task closure and fresh
cooperative/device admission, set `F1_FIT` and `F1_ADMISSION` to the actual
absolute private JSON paths. Both must be regular private files (0600) under
private parents without symlinks. Do not substitute the pending template or
claim historical f233 fit as a fresh F1 observation.

```bash
B=/mnt/downloads/dev/ai/control/.worktree/e4c20fb-final-rd/.tmp/usb-qa-e4-20261124
python3 -B "$B/run-active-f1-7db40f89.py" \
  --engine "$B/usb-stage-install-f6f85f45.py" \
  --reader "$B/launch-floating-usb-6ef7fbb5.py" \
  --adapter "$B/run-interface-f07dfda6.py" \
  --profile "$B/active-f1-profile-f749bb42.json" \
  --profile-sha256 f749bb42c7fe55100d10d72194812612d327d0f52a7f0b05f2dc033c40001105 \
  --fit "$F1_FIT" --admission "$F1_ADMISSION" \
  --attempt-dir "$B/active-f1-diagnostic-01"
```

The attempt directory must not exist; the driver creates it with mode0700.
No runtime cap, retry or automatic recovery is added. The whole two-test class
runs perf-active with all100x3 cycles. Preserve all raw/unknown/failure receipts.

The staged `active-f1-admission-template-7358a697.json` stays `allowed:false`.
Its schema is `control-usb-physical-active-f1-diagnostic-admission-v1`, purpose
`candidate-usb-f1-perf-active-diagnostic`, mode `perf-active`. Root fills the eight
actual checks, exact driver/profile/fit hashes, attempt ID, selected IME, current
device/transport, focus and integer host-expiry nanoseconds. The driver checks
literal true values and binds transport/host freshness through dispatch; no broad
inspection is added inside the armed rendezvous. It generates a new nonce.

The fit payload has no new driver-enforced schema: existing code loads and hashes
the private JSON and binds that hash into the floating reference. Root's semantic
and visual evidence remains the meaning of the fit assertion. Halley owns the
separate normal-fit helper; this lane supplies no input/launch/cleanup helper.

Runtime staging receipt: `B/f1-diagnostic-static-stage-01.json`, SHA256
f23fbb8bda24aa4634e5ab95653d14b33d8b42ca3b5eacc99fa3b45367cd0b74.
Analyzer directory: `B/f1-analyzer-2aa1ff-v1`. Its `stage-verification.json`,
SHA256306ffe90cfca8bf5180a398610da5274a3e3f4aacfd9f921fa48ef91edb5269e,
checks all eight staged files. Analyzer profile is
`usb-v4-f1-observer-profile.json`, SHA256
308e4dee297d50ecf97226dd3fc43fb08bafc9f1140385a3fdeb31ac4a792d06.

Decode and strict analysis remain pending actual terminal+closed stdout and root
authorization. Use the retained decoder and unchanged metric/order gates on RD;
do not copy raw captures to cloud or turn this diagnostic into a campaign slot.

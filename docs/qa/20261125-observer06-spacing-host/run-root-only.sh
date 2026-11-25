#!/usr/bin/env bash
# Prepared command only. ROOT executes after fresh spacing fit and admission.
set -euo pipefail
: "${SPACING_FIT:?Set root's actual fresh private spacing fit JSON path}"
: "${SPACING_ADMISSION:?Set root's actual fresh private spacing admission JSON path}"
P=/mnt/downloads/dev/ai/control/.tmp/observer06-spacing-host-review-20261125/full100
B=/mnt/downloads/dev/ai/control/.worktree/e4c20fb-final-rd/.tmp/usb-qa-e4-20261124
printf '%s  %s\n' \
  20eeeb26f12db5038886c454984ca051aa5e1adf74f752d5b4667990ca8da99f "$P/run-spacing-full100.py" \
  9a20d8d70c839757a5d755cd9dffe6307c0addc38847f06bd6fcddacdc62ff23 "$P/full100-profile.json" \
  | sha256sum --check --status
exec python3 -B "$P/run-spacing-full100.py" \
  --engine "$B/usb-stage-install-f6f85f45.py" \
  --reader "$B/launch-floating-usb-6ef7fbb5.py" \
  --adapter "$B/run-interface-f07dfda6.py" \
  --profile "$P/full100-profile.json" \
  --profile-sha256 9a20d8d70c839757a5d755cd9dffe6307c0addc38847f06bd6fcddacdc62ff23 \
  --fit "$SPACING_FIT" --admission "$SPACING_ADMISSION" \
  --attempt-dir "$B/active-spacing-full100-01"

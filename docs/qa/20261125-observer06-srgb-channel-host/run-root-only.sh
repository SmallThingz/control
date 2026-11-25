#!/usr/bin/env bash
# Prepared command only. ROOT executes after fresh srgb-channel fit and admission.
set -euo pipefail
: "${CANDIDATE_FIT:?Set root's actual fresh private srgb-channel fit JSON path}"
: "${CANDIDATE_ADMISSION:?Set root's actual fresh private srgb-channel admission JSON path}"
P=/mnt/downloads/dev/ai/control/.tmp/observer06-srgb-channel-host-review-20261125-01/full100
B=/mnt/downloads/dev/ai/control/.worktree/e4c20fb-final-rd/.tmp/usb-qa-e4-20261124
printf '%s  %s\n' \
  610399b5b9a6b2eb04acb1d0e084ea1d9e8b77f2276702c7b8ab8bca76de1774 "$P/run-srgb-channel-full100.py" \
  1b36629e9c5e30fec02b3633be6f69dc117305f57edb4c2ace6b9d3677c098d4 "$P/full100-profile.json" \
  | sha256sum --check --status
exec python3 -B "$P/run-srgb-channel-full100.py" \
  --engine "$B/usb-stage-install-f6f85f45.py" \
  --reader "$B/launch-floating-usb-6ef7fbb5.py" \
  --adapter "$B/run-interface-f07dfda6.py" \
  --profile "$P/full100-profile.json" \
  --profile-sha256 1b36629e9c5e30fec02b3633be6f69dc117305f57edb4c2ace6b9d3677c098d4 \
  --fit "$CANDIDATE_FIT" --admission "$CANDIDATE_ADMISSION" \
  --attempt-dir "$B/active-srgb-channel-full100-01"

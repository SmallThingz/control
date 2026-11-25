#!/usr/bin/env bash
# Prepared command only. ROOT executes after fresh hidden-controller fit and admission.
set -euo pipefail
: "${CANDIDATE_FIT:?Set root's actual fresh private hidden-controller fit JSON path}"
: "${CANDIDATE_ADMISSION:?Set root's actual fresh private hidden-controller admission JSON path}"
P=/mnt/downloads/dev/ai/control/.tmp/observer06-hidden-controller-host-review-20261125-01/full100
B=/mnt/downloads/dev/ai/control/.worktree/e4c20fb-final-rd/.tmp/usb-qa-e4-20261124
printf '%s  %s\n' \
  8c0007a86f9d1ffc828ad5978c703fdfe15cd963964a1e52b699c23c40012289 "$P/run-hidden-controller-full100.py" \
  e41f018158a608b1c09c8ef3be9b2248432670650f20f027ef9c80a6d2bb221d "$P/full100-profile.json" \
  | sha256sum --check --status
exec python3 -B "$P/run-hidden-controller-full100.py" \
  --engine "$B/usb-stage-install-f6f85f45.py" \
  --reader "$B/launch-floating-usb-6ef7fbb5.py" \
  --adapter "$B/run-interface-f07dfda6.py" \
  --profile "$P/full100-profile.json" \
  --profile-sha256 e41f018158a608b1c09c8ef3be9b2248432670650f20f027ef9c80a6d2bb221d \
  --fit "$CANDIDATE_FIT" --admission "$CANDIDATE_ADMISSION" \
  --attempt-dir "$B/active-hidden-controller-full100-01"

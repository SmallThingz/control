#!/usr/bin/env bash
# Prepared command only. ROOT executes after fresh outline fit and admission.
set -euo pipefail
: "${CANDIDATE_FIT:?Set root's actual fresh private outline fit JSON path}"
: "${CANDIDATE_ADMISSION:?Set root's actual fresh private outline admission JSON path}"
P=/mnt/downloads/dev/ai/control/.tmp/observer06-outline-host-review-20261125-01/full100
B=/mnt/downloads/dev/ai/control/.worktree/e4c20fb-final-rd/.tmp/usb-qa-e4-20261124
printf '%s  %s\n' \
  bc09a164f05c3e7a901f786df08c5022256552c6189a013bea2bded24b95f38d "$P/run-outline-full100.py" \
  916caa80de7d0a00d00015e06258d6ac5218952b1f34f09dca6fc6b0ae38a62e "$P/full100-profile.json" \
  | sha256sum --check --status
exec python3 -B "$P/run-outline-full100.py" \
  --engine "$B/usb-stage-install-f6f85f45.py" \
  --reader "$B/launch-floating-usb-6ef7fbb5.py" \
  --adapter "$B/run-interface-f07dfda6.py" \
  --profile "$P/full100-profile.json" \
  --profile-sha256 916caa80de7d0a00d00015e06258d6ac5218952b1f34f09dca6fc6b0ae38a62e \
  --fit "$CANDIDATE_FIT" --admission "$CANDIDATE_ADMISSION" \
  --attempt-dir "$B/active-outline-full100-01"

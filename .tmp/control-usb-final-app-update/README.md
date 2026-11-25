This lane prepares the normal QA app replacement from F1 `e0477f38…` to signed
bd555 `903efdfc…` (34,568,537 bytes), preserving installed observer `9b752d1c…`.
Target UID11519, observer UID11522 and production UID11316 remain exact guards.

The predecessor is reviewed app wrapper `dcb25ba9…` / profile `645afecd…`.
`source-delta.json` enumerates every literal change and proves the normalized
source equals that predecessor. Transport f6, phase engine bdd, lifecycle10197
and reader6ef are unchanged. The normal `pm install -r --user 0` path, separate
check/stage/install receipts, fresh admission checks and unknown/no-replay
behavior remain unchanged.

The draft has `PROFILE_SHA256=None`; `profile.pending.json` is not executable
admission. The exact QA APK, signing receipt and app audit were independently
hashed in cloud RAM. Pascal reports the same APK and metadata at the canonical
RD paths. Fresh **9b/bd555 + baseline** proof is required for this app-first
step. The separate **06/bd555** proof cannot replace it.

Focused host control selection is in `host-controls-spec.json`; no passing
result is claimed until an actual result receipt exists. Fixtures use the real
frozen phase engine with mocked device boundaries. Actual proof/audit binding
is checked separately by `../control-usb-final-candidate-update-prep/verify_binding.py`.
All retained per-test outputs go to the owned RAM directory named by that lane.

Root alone creates each fresh phase admission and operates the device. No
launch, instrumentation, stop, reset, grants, retry or observer replacement is
performed by this wrapper. The next measurement is of the combined candidate;
no causal F1 improvement or performance acceptance follows from installation.

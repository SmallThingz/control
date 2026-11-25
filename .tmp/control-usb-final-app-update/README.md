This lane prepares the normal QA app replacement from F1 `e0477f38…` to signed
bd555 `903efdfc…` (34,568,537 bytes), preserving installed observer `9b752d1c…`.
Target UID11519, observer UID11522 and production UID11316 remain exact guards.

The predecessor is reviewed app wrapper `dcb25ba9…` / profile `645afecd…`.
`source-delta.json` enumerates every literal change and proves the normalized
source equals that predecessor. Transport f6, phase engine bdd, lifecycle10197
and reader6ef are unchanged. The normal `pm install -r --user 0` path, separate
check/stage/install receipts, fresh admission checks and unknown/no-replay
behavior remain unchanged.

The original unbound draft and `profile.pending.json` are retained. The current
wrapper pins `profile.actual.json` (`6aeede362dd4ff7d6882d6238d179377fdbbf1d6377ca391ecd2c30571b71b36`),
including fresh **9b/bd555 + baseline** proof. Actual cloud/RAM prepare and
actual RD prepare both passed with sockets forbidden. The separate
**06/bd555** proof does not replace this app-first binding.

Ten selected controls passed on the unbound draft in 0.410s using synthetic
metadata, real frozen phase code and mocked device boundaries. Final source
changes only the profile pin; `binding-delta.json` proves normalized module AST
equality. Actual proof/audit binding is separately recorded by
`bound-prepare.json` and the actual RD readback. No fixture test was represented
as an actual phone operation.
All retained per-test outputs go to the owned RAM directory named by that lane.

Root alone creates each fresh phase admission and operates the device. No
launch, instrumentation, stop, reset, grants, retry or observer replacement is
performed by this wrapper. The next measurement is of the combined candidate;
no causal F1 improvement or performance acceptance follows from installation.

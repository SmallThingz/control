# Disabled external-controller render binding

Production commit **b4d1fae436b01b18ee74a29929b34837977dbbaa**, parent **01be3f8e1f87b9a7668b64a2ab84df34ff406583**, changes only `PhoneActivity.kt`: four lines at the start of `renderController()` set its section to `GONE` and return when `externalBridge` is false. Source SHA256: `9fc86e3d80e7058bc91eac15271b8576549f8459754ea7d94d928676fdd01f35`. Patch SHA256: `cccda6c71da31e2cea52e09fa159cf5d61f192d8ddc88dbe392042a1261bdb63`.

The invariant is narrow: `externalBridge` is a private immutable `false` field, and the old method ends by setting this same section to `GONE` under that condition. Between entry and that final assignment, it only derives controller text, updates this section's descendants, binds its forget button, and enumerates these children. `savedController()` is a pure read of in-memory controller metadata. `PhoneStyle.bindButton` delegates to the shared widget's button binding; it does not operate the controller store or lifecycle.

The patch avoids those hidden bindings, resource formatting and child traversal. Hidden descendants retain their previous presentation; controller/application state does not change. No supported runtime transition can flip the immutable flag and expose stale descendants. The enabled path remains byte-identical, including its resource/error behavior. The view hierarchy is still constructed normally; there is no render cache, skipped provider refresh, or broad hidden-panel pruning.

Everything outside this method is byte-identical. In particular, `render()` still executes its visible status rendering, permissions/capability updates and window protection before calling `renderController()`. `renderStatus`, controller load/save/forget/revision handling, background recovery, settings configuration/error paths, and all callbacks are untouched. Preservation of those paths is established by the exact source delta, not by claiming host doubles reproduce Android/service behavior.

Focused validation used the exact original and candidate Kotlin method bodies, plus the exact `savedController()` expression, compiled **once** with retained Kotlin 2.4.21 dependencies. All outputs and compiler input hashes are retained under `host-controls-01`:

| Control | Passed | Failed | Interpretation |
|---|---:|---:|---|
| Candidate | 341 | 0 | 160 enabled-state equivalence cases, 160 disabled no-descendant-work cases, 20 error-path cases, one repeated-render case |
| Original work control | 170 | 171 | Enabled behavior agrees; original still performs hidden descendant work |
| Guard after metadata read | 170 | 171 | Rejects a late guard |
| Inverted flag predicate | 0 | 341 | Rejects incorrect path selection |
| Missing early return | 170 | 171 | Rejects hiding without skipping work |

Result SHA256: `a2a3a2592882682a5325646d68dd02141c0bf063f91a262059504c32f4238ca5`. The matrix covers missing/unavailable/local/bridge metadata, readiness, forget/load/save error notices, busy export state, and visible/hidden sibling children. Enabled-path injected failures preserve the exact call prefix and outcome. Disabled-path controls show those unused dependencies are not touched. No full application, Gradle, native, Android or device build/test was performed.

Limits: view/resource/style doubles do not measure Android layout, accessibility, scheduling or elapsed performance. Suppressing unused hidden bindings also suppresses exceptions originating only in those skipped bindings; enabled-path exceptions and other application errors remain unchanged. No measured speedup or attribution to the prior sampling is claimed. Root owns integration against actual sampling, and all built candidate/APK identities remain unchanged.

The isolated worktree and all compiler outputs are in `/dev/shm/control-hidden-controller-render-pascal-v1`. Raw generated source and logs remain there; committed `.gz` copies are lossless and independently bound to the result receipt. No RD or phone action occurred.

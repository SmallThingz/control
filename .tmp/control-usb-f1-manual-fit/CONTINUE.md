# Root-only F1 normal Settings and owned-task closure

The helper imports without I/O. Root owns launch, Home review, each input and
closure. It accepts only e047/fa370/a0 with unchanged observer9b, QA UID11519,
observer UID11522 and [40,300,1040,1900]/421dpi/rotation0/display0. It never
launches, instruments, enters editor text, retries or grants visual-fit approval.

Use RD `settings-close-halley-v3.py`. v1 is retained but its observer package
lookup lacked the engine's scoped QA override and would hold. v2 fixed that;
independent review found the retained6ef parser's broad Task-line selector would
still falsely hold fresh guards, and buffered shell reads could lose partial
stdout/stderr on transport exceptions. Both versions remain superseded evidence.
v3 derives only the historical structural `* Task{` header selector in memory
from exact6ef function source. Full raw input, all-reference `qa_heads` uniqueness,
and all other original identity/visibility checks remain unchanged. It also
opens exclusive0600 raw sinks before shell dispatch, preserving partial streams
on exceptions; no terminal/drained assertion is written without terminal return.
The original root launch script031eecc remains root-owned. Its screen terminal
status should be recorded before success assertions to preserve failed captures.

Load this helper with the existing `d.module(path, EXACT_SOURCE_SHA)` after
loading pinned 7db/f6/6ef modules as in root's launch script. Use its existing
`b=e.Adb()` and `reader=m.Reader(a)` with the admitted transport; no hardcoded
task/window/activity IDs. Hash root's actual `before.json`, `guard.json` and
`owned.json` and supply those exact reviewed hashes:

```python
ctx = helper.pinned_context(e, B/'f1-normal-fit-01', {
    'before': ACTUAL_BEFORE_SHA, 'guard': ACTUAL_GUARD_SHA,
    'owned': ACTUAL_OWNED_SHA})
helper.settings_click(d,e,m,b,reader,ctx,B/'f1-settings-click-01',
    ROOT_VIEWED_SETTINGS_X,ROOT_VIEWED_SETTINGS_Y,
    B/'f1-normal-fit-01/home.png',ACTUAL_VIEWED_HOME_PNG_SHA)
helper.view(d,e,m,b,reader,ctx,B/'f1-settings-view-01')
# After root has viewed the retained Settings hierarchy and PNG:
helper.close(d,e,m,b,reader,ctx,B/'f1-owned-close-01')
```

Every path must be new; do not retry or overwrite a failed step. Root must choose
Settings coordinates from the actual Home PNG, not historical coordinates. The
helper verifies task/activity/window and bounds, not the semantic meaning of a
coordinate. Fresh guards precede input and capture and follow each operation.
Root must keep exclusive input ownership across each operation. No continuous
isolation claim is made by these point samples.

View retains `hierarchy.stdout` (raw uiautomator /dev/tty output), `screen.stdout`
(PNG bytes), stderr, terminal/unknown records and filtered owned/public samples.
Both are private artifacts, not metadata-only evidence. Root must inspect actual
Home and Settings content, empty unused editors, disabled Apply and relevant
normal-choice/onboarding state before any actual-fit assertion. A source helper
cannot infer those facts from the prior 825c historical receipt.

Close runs only `am stack remove <exact owned task>`. It checks the same owned
record immediately beforehand and uses 7db observe only after removal. STOPPING,
focus drift, remaining QA references or other unknowns hold with original raw
outcomes retained; no retry or automatic follow-up. A later root read may be a
separate receipt. No private-data, runtime or performance acceptance follows.

Final root fit JSON should reference actual source/app/library, helper8ad,
observer9b, Home/Settings PNG and semantic observations, owned task and closure
provenance. Keep historical825c explicitly historical. Root supplies the actual
fit hash and eight truthful diagnostic-admission checks; this helper leaves
manual fit false. No agent device execution is authorized by this packet.

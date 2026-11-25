# Fresh 903 / observer06 normal fit for root's next trace

Ready source packet; no device action or fresh fit is claimed by this preparation.
Root alone runs this after the current peer scene finishes and the next actual
physical baseline is suitable. The previously closed task37219 and its records
are not reused. No app/build/UI source or reader/engine/helper/driver changed.

RD packet: `/mnt/downloads/control-usb-903-trace-fit-prep-20261125-02`.

## Root invocation

Launch a fresh normal Home task:

```sh
python3 -B /mnt/downloads/control-usb-903-trace-fit-prep-20261125-02/sources/root-903-normal-fit-02.py
```

Launch SHA256: `723f5a1278ff45c031dc49b999ad373936f5f88f3007f0a37abdd8434800baf2`.
Continuation SHA256: `fe8995c759fe28548f23b9dce963010e7cc5ee37d524c77faa0fc888f1b2f6c0`.

Root reviews the actual new `/mnt/downloads/dev/ai/control/.worktree/e4c20fb-final-rd/.tmp/usb-qa-e4-20261124/bd555-observer06-normal-fit-02/home.png`.
Then bind only these fresh context records:

```sh
USB903_CONTEXT="$(python3 -B - <<'PY'
from pathlib import Path
import hashlib,json
p=Path('/mnt/downloads/dev/ai/control/.worktree/e4c20fb-final-rd/.tmp/usb-qa-e4-20261124/bd555-observer06-normal-fit-02')
print(json.dumps({n:hashlib.sha256((p/(n+'.json')).read_bytes()).hexdigest() for n in ('before','guard','owned')}))
PY
)"
USB903_HOME_SHA="$(sha256sum /mnt/downloads/dev/ai/control/.worktree/e4c20fb-final-rd/.tmp/usb-qa-e4-20261124/bd555-observer06-normal-fit-02/home.png | cut -d ' ' -f 1)"
```

Set `USB903_SETTINGS_X` and `USB903_SETTINGS_Y` from that actual new Home image.
The following makes one guarded Settings click and captures Settings:

```sh
: "${USB903_SETTINGS_X:?Root-selected X from fresh Home required}"
: "${USB903_SETTINGS_Y:?Root-selected Y from fresh Home required}"
python3 -B /mnt/downloads/control-usb-903-trace-fit-prep-20261125-02/sources/root-903-continue-02.py settings "$USB903_CONTEXT" "$USB903_SETTINGS_X" "$USB903_SETTINGS_Y" "$USB903_HOME_SHA"
```

After root confirms Settings is the current scene, return to Home:

```sh
python3 -B /mnt/downloads/control-usb-903-trace-fit-prep-20261125-02/sources/root-903-continue-02.py back "$USB903_CONTEXT"
```

Back sends exactly one `input -d 0 keyevent 4`, with unchanged owned-task/window
guards before and after, then a guarded Home view. Root reviews
`bd555-observer06-home-return-view-02/screen.stdout`. It is not an automatic
semantic assertion that Home is displayed. If Back exits the app or any guard
fails, the sequence holds without retry.

**Leave the owned Home task available for root's current-candidate trace.**
This packet starts no trace, measures no workload, and supplies no performance
acceptance. A baseline comparison is a separate later root decision.

After root is finished with that task, close it:

```sh
python3 -B /mnt/downloads/control-usb-903-trace-fit-prep-20261125-02/sources/root-903-continue-02.py close "$USB903_CONTEXT"
```

## Distinct attempts and unchanged pins

All output paths are beneath `/mnt/downloads/dev/ai/control/.worktree/e4c20fb-final-rd/.tmp/usb-qa-e4-20261124`:

- `bd555-observer06-normal-fit-02`
- `bd555-observer06-settings-click-02`
- `bd555-observer06-settings-view-02`
- `bd555-observer06-back-home-02`
- `bd555-observer06-home-return-view-02`
- `bd555-observer06-owned-close-02`

They were absent at preparation. Exclusive creation and context byte hashes remain
enforced. Do not reuse old records or rerun a partially used attempt.

Sources reuse the verified dependency packet
`/mnt/downloads/control-usb-903-normal-fit-prep-20261125-01`:
driver86fb2372, v4 helper7aff386d, app903efdfc/observer06fcdc34;
enginef6f85f45 and reader6ef7fbb5 remain at the output base above.
Full pins and path mappings are in `invocation-profile.json`.

The existing reader already calls `focus(display_zero(...))` in baseline and
post-launch checks. It requires one recognized display0 section and one concrete
focus pair within it, checks the QA activity's physical display0 and input
displayId0/owner UID, and retains the other guards unchanged. It does not require
only one focus globally. Existing `canonical` expands `package/.MainActivity`
to `package/package.MainActivity` after strict syntax validation; no identity
comparison was relaxed.

The supplied actual retained display fixture parsed successfully. Its recorded
display IDs were [0]; the initial control's assumption that it still contained628
failed, so no real628 fixture pass is claimed. The later peer report says the
virtual display disappeared. No fresh device dump was requested.

Focused host checks cover the new Back path's success and pre-guard,
post-guard, and command failures; all four passed. They extracted only the pure
function AST and used call-recording stubs, with output in owned cloud RAM.
No launcher/continuation top-level code was imported or executed in preparation.
The helper still treats `uiautomator dump /dev/tty` as capture only; an
acknowledgment is not actual XML or semantic proof. Root judges each new image.

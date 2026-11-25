# Exact b13 combined app-only update and fresh normal fit

Source packet ready; root owns all USB actions and coordinates the peer sequence.
Averroes owns CM. Preparation made no device/ADB/socket calls, generated no live
admission, and executed no update or fit phase. The shared engines remain unchanged.

RD packet: `/mnt/downloads/control-usb-b13-update-fit-prep-20261125-01`.

## Candidate and preserved observer

- Candidate: `b13e227f40b9fca124e17b5cf75cc3f5b07f3b436c86fde669db2827186401f4`,
  **34,568,537 bytes**; host file verified against the exact producer handoff.
- Source: `e99027b893339fa7bf0bca0d1e8f4221b2294be9`,
  parent `462b65bd6051c9054e83221171ecb40f87e6358c`;
  library `a0e6cc74e6a5b16e4a4717e614d08aadab02ba88`.
- Same signer: `52e99e059ac6720c9e09ff33766dca5eb90d97cead0ffa3566c60f18c7d01654`.
  Exact signing receipt and packaging audit passed the existing host validator.
- Required installed predecessor: 903efdfc... /34,568,537 bytes, QA UID11519.
- Observer stays **06fcdc34... /836,385 bytes /UID11522**, source3d8c/librarye17.
  There is no observer install. Candidate-produced test classes are not relabeled
  as the selected observer; no new observer compatibility proof is claimed.

The APK is read in place at:

```text
/mnt/downloads/dev/ai/control/.worktree/settings-status-qa-rd/.tmp/qa-build-settings-status-20261125/artifacts/control-uiqa-signed.apk
```

The exact sibling `completed-handoff.json` is retained as
`producer-completed-handoff.json`, SHA256
`6ca2101e562c775d96421d6fe223a358ae9c3d9938b76532949dd6dad2512d68`.
Its original runtime/production acceptance flags remain false.

## Root update: one reviewed phase at a time

First verify this packet's host bytes:

```sh
cd /mnt/downloads/control-usb-b13-update-fit-prep-20261125-01
sha256sum -c SHA256SUMS
```

After root has reviewed the candidate audit and has its coordinated USB slot,
capture a new actual predecessor reference:

```sh
python3 -B /mnt/downloads/control-usb-b13-update-fit-prep-20261125-01/root-app-phase-01.py observe
```

Root reviews that actual preflight. Then run **each phase separately**, review
its actual outcome, and proceed only on known success:

```sh
python3 -B /mnt/downloads/control-usb-b13-update-fit-prep-20261125-01/root-app-phase-01.py check
```

```sh
python3 -B /mnt/downloads/control-usb-b13-update-fit-prep-20261125-01/root-app-phase-01.py stage
```

```sh
python3 -B /mnt/downloads/control-usb-b13-update-fit-prep-20261125-01/root-app-phase-01.py install
```

The root phase helper creates each admission only from fresh actual observations
and the new `observe-preflight.json`. Existing dispatch freshness, exact transport,
boot/production identity, foreground/IME/external-state, observer, UID and
preservation checks remain enforced. The normal install is `pm install -r --user 0`;
no downgrade, clear, permission grant, observer replacement, retry, or private-data
preservation claim is added. Installation does not qualify runtime or performance.

New update receipts live under this packet's `root-b13-app-operation-01/` and
`b13-app-update-01/`. Candidate staging uses
`/data/local/tmp/control-usb-b13-app-b13e227f40b9fca1/control-uiqa.apk`.
These are new paths. Do not overwrite or replay a held/unknown/partially used phase.

## Root fresh fit after successful install

```sh
python3 -B /mnt/downloads/control-usb-b13-update-fit-prep-20261125-01/root-b13-normal-fit-01.py
```

Root reviews the actual new
`/mnt/downloads/dev/ai/control/.worktree/e4c20fb-final-rd/.tmp/usb-qa-e4-20261124/b13-observer06-normal-fit-01/home.png`.
Bind its three actual records and image:

```sh
B13_CONTEXT="$(python3 -B - <<'PY'
from pathlib import Path
import hashlib,json
p=Path('/mnt/downloads/dev/ai/control/.worktree/e4c20fb-final-rd/.tmp/usb-qa-e4-20261124/b13-observer06-normal-fit-01')
print(json.dumps({n:hashlib.sha256((p/(n+'.json')).read_bytes()).hexdigest() for n in ('before','guard','owned')}))
PY
)"
B13_HOME_SHA="$(sha256sum /mnt/downloads/dev/ai/control/.worktree/e4c20fb-final-rd/.tmp/usb-qa-e4-20261124/b13-observer06-normal-fit-01/home.png | cut -d ' ' -f 1)"
```

Root sets `B13_SETTINGS_X` and `B13_SETTINGS_Y` from that new Home image, then:

```sh
: "${B13_SETTINGS_X:?Root-selected X from fresh b13 Home required}"
: "${B13_SETTINGS_Y:?Root-selected Y from fresh b13 Home required}"
python3 -B /mnt/downloads/control-usb-b13-update-fit-prep-20261125-01/root-b13-continue-01.py settings "$B13_CONTEXT" "$B13_SETTINGS_X" "$B13_SETTINGS_Y" "$B13_HOME_SHA"
```

After root views Settings, return to Home:

```sh
python3 -B /mnt/downloads/control-usb-b13-update-fit-prep-20261125-01/root-b13-continue-01.py back "$B13_CONTEXT"
```

Root reviews `b13-observer06-home-return-view-01/screen.stdout`.
Keep the owned Home task only as needed for root's separately coordinated work.
When root is finished:

```sh
python3 -B /mnt/downloads/control-usb-b13-update-fit-prep-20261125-01/root-b13-continue-01.py close "$B13_CONTEXT"
```

All fit output paths are under the unchanged RD base above and use the new prefix
`b13-observer06-` with suffixes `normal-fit-01`, `settings-click-01`,
`settings-view-01`, `back-home-01`, `home-return-view-01`, `owned-close-01`.
No old task, fit, image, coordinates, admission or context is reused.

The unchanged helper requires exact display0/task/window, ownership, geometry,
IME/keyguard and external-state checks. It retains exclusive sinks and fail-closed
receipts. `/dev/tty` may yield only an acknowledgment; root must judge actual
new images. No positive fit record is invented.

## Pins and preparation checks

| File | SHA256 |
| --- | --- |
| `root-app-phase-01.py` | `d3a1f0c4f504363c4f277a1f53cb30ed36e7e5f2694accea0166b369fdaa2f08` |
| `app_update.py` | `b6f98cfc447a63c0bfa5a8b862014df2156cfebbab55e62e2841ea17cc67f7e2` |
| `app-profile.json` | `f98aae0998095d45ba5895e1d31b65cf1dfab2dad184096b95410cc1bfd8af99` |
| `root-b13-normal-fit-01.py` | `28922194d7a30d47976bcbf3b03b6441d332196ae1d2556a593be39135d0aa7a` |
| `root-b13-continue-01.py` | `31ef2ac4d2367fa009162bb541fdfae53497482f50ca78275bd030c53189587b` |
| `fit/driver.py` | `e3b19d93c26c6c56a82ee1d933b5e040431faaba2745ef6a9d38630787668c89` |
| `fit/settings-close.py` | `2957340d5ffec708ee7b03da0914cfe09eb1a94565792fc97d964af39ddb23d5` |

The updater derives directly from c93 packet `78ba8e7`; only candidate/profile/
path/schema literals changed. Installed903 remains the predecessor. Its function ASTs
normalize identically; fit function ASTs are unchanged. Reader6ef7, enginef6f8,
phase enginebdd1 and lifecycle1019 bytes were verified in place.
The fit driver is used only for its existing module loader and observation;
its instrumentation CLI is outside this packet's invocation sequence.

`source-binding-checks.json` and `host-readiness.json` record the bounded checks.
Host `prepare()` ran with device-capable entry points forbidden, reading only
profile/module/audit bytes. No phase or launch script was imported/executed. Existing c93 sources and its failed
preflight remain untouched. Root independently owns trace-controller label changes.
No broad tests/builds, framework expansion or capture/workload cap was added;
existing dispatch-admission freshness guards remain unchanged.

Runtime comparisons concern the **whole combined e990 change** against installed903,
including the provider-marker and real Undo-footer changes. They do not isolate a
marker effect. This preparation claims no runtime or performance acceptance.

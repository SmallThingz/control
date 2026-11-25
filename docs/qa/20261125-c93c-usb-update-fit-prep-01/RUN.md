# Exact c93c app-only update and fresh normal fit

Source packet ready; root owns all USB actions and coordinates the peer sequence.
Averroes owns CM. Preparation made no device/ADB/socket calls, generated no live
admission, and executed no update or fit phase. The shared engines remain unchanged.

RD packet: `/mnt/downloads/control-usb-c93c-update-fit-prep-20261125-01`.

## Candidate and preserved observer

- Candidate: `c93c1b1cfd0ee3d9125b5f4ea7b2f6dbe96705ef286f8419eab13bd15f46ab22`,
  **34,568,537 bytes**; host file verified against the exact producer handoff.
- Source: `462b65bd6051c9054e83221171ecb40f87e6358c`,
  parent `bd555487b3c746c65006b606fe1dab2ac7197977`;
  library `a0e6cc74e6a5b16e4a4717e614d08aadab02ba88`.
- Same signer: `52e99e059ac6720c9e09ff33766dca5eb90d97cead0ffa3566c60f18c7d01654`.
  Exact signing receipt and packaging audit passed the existing host validator.
- Required installed predecessor: 903efdfc... /34,568,537 bytes, QA UID11519.
- Observer stays **06fcdc34... /836,385 bytes /UID11522**, source3d8c/librarye17.
  There is no observer install. Candidate-produced test classes are not relabeled
  as the selected observer; no new observer compatibility proof is claimed.

The APK is read in place at:

```text
/mnt/downloads/dev/ai/control/.worktree/provider-marker-qa-rd/.tmp/qa-build-provider-marker-20261125/artifacts/control-uiqa-signed.apk
```

The exact sibling `completed-handoff.json` is retained as
`producer-completed-handoff.json`, SHA256
`d339e0b9bb65d90a794e9e92322965cbeca3145da79c9a4fdc2c7dfa2038801d`.
Its original runtime/production acceptance flags remain false.

## Root update: one reviewed phase at a time

First verify this packet's host bytes:

```sh
cd /mnt/downloads/control-usb-c93c-update-fit-prep-20261125-01
sha256sum -c SHA256SUMS
```

After root has reviewed the candidate audit and has its coordinated USB slot,
capture a new actual predecessor reference:

```sh
python3 -B /mnt/downloads/control-usb-c93c-update-fit-prep-20261125-01/root-app-phase-01.py observe
```

Root reviews that actual preflight. Then run **each phase separately**, review
its actual outcome, and proceed only on known success:

```sh
python3 -B /mnt/downloads/control-usb-c93c-update-fit-prep-20261125-01/root-app-phase-01.py check
```

```sh
python3 -B /mnt/downloads/control-usb-c93c-update-fit-prep-20261125-01/root-app-phase-01.py stage
```

```sh
python3 -B /mnt/downloads/control-usb-c93c-update-fit-prep-20261125-01/root-app-phase-01.py install
```

The root phase helper creates each admission only from fresh actual observations
and the new `observe-preflight.json`. Existing dispatch freshness, exact transport,
boot/production identity, foreground/IME/external-state, observer, UID and
preservation checks remain enforced. The normal install is `pm install -r --user 0`;
no downgrade, clear, permission grant, observer replacement, retry, or private-data
preservation claim is added. Installation does not qualify runtime or performance.

New update receipts live under this packet's `root-c93-app-operation-01/` and
`c93-app-update-01/`. Candidate staging uses
`/data/local/tmp/control-usb-c93c-app-c93c1b1cfd0ee3d9/control-uiqa.apk`.
These are new paths. Do not overwrite or replay a held/unknown/partially used phase.

## Root fresh fit after successful install

```sh
python3 -B /mnt/downloads/control-usb-c93c-update-fit-prep-20261125-01/root-c93-normal-fit-01.py
```

Root reviews the actual new
`/mnt/downloads/dev/ai/control/.worktree/e4c20fb-final-rd/.tmp/usb-qa-e4-20261124/c93c-observer06-normal-fit-01/home.png`.
Bind its three actual records and image:

```sh
C93_CONTEXT="$(python3 -B - <<'PY'
from pathlib import Path
import hashlib,json
p=Path('/mnt/downloads/dev/ai/control/.worktree/e4c20fb-final-rd/.tmp/usb-qa-e4-20261124/c93c-observer06-normal-fit-01')
print(json.dumps({n:hashlib.sha256((p/(n+'.json')).read_bytes()).hexdigest() for n in ('before','guard','owned')}))
PY
)"
C93_HOME_SHA="$(sha256sum /mnt/downloads/dev/ai/control/.worktree/e4c20fb-final-rd/.tmp/usb-qa-e4-20261124/c93c-observer06-normal-fit-01/home.png | cut -d ' ' -f 1)"
```

Root sets `C93_SETTINGS_X` and `C93_SETTINGS_Y` from that new Home image, then:

```sh
: "${C93_SETTINGS_X:?Root-selected X from fresh c93 Home required}"
: "${C93_SETTINGS_Y:?Root-selected Y from fresh c93 Home required}"
python3 -B /mnt/downloads/control-usb-c93c-update-fit-prep-20261125-01/root-c93-continue-01.py settings "$C93_CONTEXT" "$C93_SETTINGS_X" "$C93_SETTINGS_Y" "$C93_HOME_SHA"
```

After root views Settings, return to Home:

```sh
python3 -B /mnt/downloads/control-usb-c93c-update-fit-prep-20261125-01/root-c93-continue-01.py back "$C93_CONTEXT"
```

Root reviews `c93c-observer06-home-return-view-01/screen.stdout`.
Keep the owned Home task only as needed for root's separately coordinated work.
When root is finished:

```sh
python3 -B /mnt/downloads/control-usb-c93c-update-fit-prep-20261125-01/root-c93-continue-01.py close "$C93_CONTEXT"
```

All fit output paths are under the unchanged RD base above and use the new prefix
`c93c-observer06-` with suffixes `normal-fit-01`, `settings-click-01`,
`settings-view-01`, `back-home-01`, `home-return-view-01`, `owned-close-01`.
No old task, fit, image, coordinates, admission or context is reused.

The unchanged helper requires exact display0/task/window, ownership, geometry,
IME/keyguard and external-state checks. It retains exclusive sinks and fail-closed
receipts. `/dev/tty` may yield only an acknowledgment; root must judge actual
new images. No positive fit record is invented.

## Pins and preparation checks

| File | SHA256 |
| --- | --- |
| `root-app-phase-01.py` | `27dcf7f6f1a43e776bd2bb0a18d9342a06484c641ef5d1dd66e70002d47945c2` |
| `app_update.py` | `fd45aacad9b85d1ebaf5263204babd70cf54982be6157f92ce0aac1bc486d240` |
| `app-profile.json` | `5f454cd01ca9d072442ad7fdfce102eeeed4b676a462e383b08c6f9b4d0734bc` |
| `root-c93-normal-fit-01.py` | `ae14190feb29becd73c4642ef7fa0475279894c7825f719c015ce34739d02b13` |
| `root-c93-continue-01.py` | `e2ed1793e05d9c722eb8090b20dcf071c635e2d12664188c5b0439fb6c543267` |
| `fit/driver.py` | `8a6e6bf342fe6ca18abe5f3a16513e81fcb1baa54acab32f1ba8876aec381cac` |
| `fit/settings-close.py` | `063ad22d75a1e6c12983556b8cc1feff008dc7d7c4eb1e9791ed7544978fe879` |

The updater derives from reviewed `restore-903` wrapperd35ac28c with only exact
candidate/predecessor/profile/schema/staging bindings changed. Its function ASTs
normalize identically; fit function ASTs are unchanged. Reader6ef7, enginef6f8,
phase enginebdd1 and lifecycle1019 bytes were verified in place.
The fit driver is used only for its existing module loader and observation;
its instrumentation CLI is outside this packet's invocation sequence.

`source-binding-checks.json` and `host-readiness.json` record the bounded checks.
Host `prepare()` ran with device-capable entry points forbidden, reading only
profile/module/audit bytes. No phase or launch script was imported/executed.
No broad tests/builds, framework expansion or capture/workload cap was added;
existing dispatch-admission freshness guards remain unchanged.

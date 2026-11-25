# Root-only 903 / bd555 + a0 / observer06 manual fit

Source packet ready; actual launch, Home/Settings review, and close are pending root.
This preparation performed no device actions, builds, installs, or runtime acceptance.
Use only after root has completed the separately coordinated candidate and observer update.

RD packet: `/mnt/downloads/control-usb-903-normal-fit-prep-20261125-01`.
Cloud worktree: `/workspace/control/.worktree/usb-903-normal-fit`.
All changed repository paths are beneath `docs/qa/20261125-usb-903-normal-fit-prep/`.

## Exact bindings

| Item | SHA256 / revision |
| --- | --- |
| Signed app | `903efdfcfa1a6ef4c01ab0a161da31dfe3c228f211e714021a72945a17bfe51f` |
| App source | `bd555487b3c746c65006b606fe1dab2ac7197977` |
| Library source | `a0e6cc74e6a5b16e4a4717e614d08aadab02ba88` |
| Observer APK | `06fcdc3421bffbac24b8e434a33c5d3f2c23f0bec83feb21c8e4d9c8d869c03c` |
| `sources/run-active-lifecycle-86fb2372.py` | `86fb2372d9fe9793280997296ecf1ceaf115c56ac8e6b1ab09a8c02b7c6df786` |
| `active-lifecycle-profile.json` | `f12cab01be7b4a89bb29d22cafb6ff1c705866d62540b488fd84edd1036540b6` |
| `sources/settings-close-root-v4-903.py` | `7aff386dcdf570027345f374b0006787a28a9d040d51aee62411ead118357bdc` |
| `sources/root-903-normal-fit-01.py` | `f2362ed2c360552b67a6360a2ecabb35123aff235c9d068b8aa7d8c6a7597ca0` |
| `sources/root-903-continue-01.py` | `d975d85693ef48a331cb1afc418cd3375fedfd88582e41963a2e4d08651ecc31` |

Driver/profile are byte-identical copies of Kuhn's committed preparation at
`5c3fe016cf90e4812fc913faf8b1121b275c67ce`; there are no shared driver edits.
Root confirmed these bindings. Coordination was relayed to Planck and Linnaeus;
a separate Kuhn acknowledgment has not yet been observed.

The 00:31:59 UTC sealed identity status and canonical handoff were read at
`/workspace/control/.worktree/physical-ime-attempt2-evidence/.tmp/bd555487-two-app-proof/{status.json,canonical-handoff.json}`.
Both exact903 observer9b/06 proofs are accepted offline: 67 supported references/app,
zero other gaps or inverse collisions. Five hidden SDK methods remain unverified;
historical baseline compiled configuration remains missing. This is no runtime,
performance, or production acceptance. See `proof-reference.json` for source hashes.

## Root RUN sequence

Run the following only on RD, by root's USB owner. Do not import the launch or
continuation scripts for inspection: they dispatch device commands at top level.
The copied diagnostic driver's CLI is outside this manual-fit sequence.

First verify packet integrity (host files only):

```sh
cd /mnt/downloads/control-usb-903-normal-fit-prep-20261125-01
sha256sum -c SHA256SUMS
```

1. After the separately coordinated update, root launches a fresh normal task:

```sh
python3 -B /mnt/downloads/control-usb-903-normal-fit-prep-20261125-01/sources/root-903-normal-fit-01.py
```

The new records and Home PNG are under:

```text
/mnt/downloads/dev/ai/control/.worktree/e4c20fb-final-rd/.tmp/usb-qa-e4-20261124/bd555-observer06-normal-fit-01/
```

Root must review that actual new `home.png`, the task/geometry receipts, and Home fit.
Choose the Settings point from that exact image. No old F1 coordinate, task,
Home/Settings image, context, fit, or admission record is supplied or reusable.

2. Once the launch succeeded and root reviewed Home, derive hashes solely from its
new records (host files only):

```sh
USB903_CONTEXT="$(python3 -B - <<'PY'
from pathlib import Path
import hashlib,json
p=Path('/mnt/downloads/dev/ai/control/.worktree/e4c20fb-final-rd/.tmp/usb-qa-e4-20261124/bd555-observer06-normal-fit-01')
print(json.dumps({n:hashlib.sha256((p/(n+'.json')).read_bytes()).hexdigest() for n in ('before','guard','owned')}))
PY
)"
USB903_HOME_SHA="$(sha256sum /mnt/downloads/dev/ai/control/.worktree/e4c20fb-final-rd/.tmp/usb-qa-e4-20261124/bd555-observer06-normal-fit-01/home.png | cut -d ' ' -f 1)"
```

Set `USB903_SETTINGS_X` and `USB903_SETTINGS_Y` to root's actual selected point;
then invoke the one Settings click and guarded view:

```sh
: "${USB903_SETTINGS_X:?Root must set the actual Settings X from new Home}"
: "${USB903_SETTINGS_Y:?Root must set the actual Settings Y from new Home}"
python3 -B /mnt/downloads/control-usb-903-normal-fit-prep-20261125-01/sources/root-903-continue-01.py settings "$USB903_CONTEXT" "$USB903_SETTINGS_X" "$USB903_SETTINGS_Y" "$USB903_HOME_SHA"
```

Root reviews the new `bd555-observer06-settings-view-01/screen.stdout` PNG and
`hierarchy.stdout`. The unchanged helper requests `uiautomator dump /dev/tty`;
historically this could yield only an acknowledgment. Successful shell exit does
not prove complete XML or Settings semantics. Any further actual root inspection
is separately owned by root; this packet adds no scroll/dump fallback.

3. Root closes only the exact retained owned task:

```sh
python3 -B /mnt/downloads/control-usb-903-normal-fit-prep-20261125-01/sources/root-903-continue-01.py close "$USB903_CONTEXT"
```

All four attempt directories share the base above and are new, exclusive paths:

| Operation | Directory |
| --- | --- |
| Launch/Home | `bd555-observer06-normal-fit-01` |
| Settings click | `bd555-observer06-settings-click-01` |
| Settings view | `bd555-observer06-settings-view-01` |
| Exact-task close | `bd555-observer06-owned-close-01` |

Do not retry, delete, overwrite, or rename a partially used attempt to bypass an
exclusive-path failure. Preserve its receipts and stop for root disposition.
Root's later actual fit/admission must reference these new observations and exact
903/06 bindings. No fit/admission JSON or positive visual-fit assertion is generated
by this prep. The helper deliberately retains `manual_visual_fit=False`.

## Source evidence and remaining gaps

| Check | Actual outcome / boundary |
| --- | --- |
| v4 `a8f2078...` source | Only APP/OBSERVER/DRIVER values changed; complete normalized module AST equal |
| RD normal-fit03 `455660ee...` | Five exact binding/path replacements, all function source unchanged |
| RD continue02 `555a4dba...` | Eight exact binding/path replacements, all function source unchanged |
| Strict sink/current-task/geometry/security/stream guards | Exact source preserved, including fail-closed checks and exclusive stream sinks |
| Kuhn driver/profile | Exact 86fb/f12cab bytes; existing 26 driver controls not repeated |
| Packet controls | `verify-source-delta.py` passed; exact replacements and Python syntax checked without imports or device dispatch |
| Original/root source provenance | Three hash-bound source snapshots in `originals/`; executable mappings in `source-bindings.json` |
| Host dependencies | Existing engine f6f85f45 and reader6ef7fbb5 bytes verified on RD; not modified |
| Actual new Home/Settings and close | Pending root; no new task ID, tap point, fit, acceptance, or performance result claimed |

Controls ran with owned RAM output at
`/dev/shm/control-usb903-source-delta-20261125-02/`; result is preserved here as
`source-delta-result.json`. The first source check passed before RD staging had to
move because RD RAM was full. The final check repeated only the changed path-bound
comparison. Four zero-byte failed staging files remain preserved beneath
`/dev/shm/control-usb-903-normal-fit-prep-20261125-01/`; that directory is **not a
runnable packet**. The small final RD source packet is outside the shared checkout.

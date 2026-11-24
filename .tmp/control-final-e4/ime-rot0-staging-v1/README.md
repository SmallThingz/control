# Current e4 portrait IME fixture preparation

Root reports actual normal Home v2 task **8831**, logical **1220 x 1952** at
**464 dpi**, rotation **0**, bounds **[0,250,1220,2202]**, after the user returned
to portrait. Root visually reviewed the first-window image: all Home controls
readable, unclipped and unobscured. This is Home-only evidence; the Settings
snapshot and full manual qualification remain pending. This task did not inspect
or export an image or operate the phone.

Use [fixture.example.json](fixture.example.json) with CLI geometry
`1220x1952@0` as the prospective current example. It binds exact f233/e4/e17/bf76
and the floating-helper digest. Only `manual_reference_path` and
`manual_reference_sha256` are null. It is not a runnable fixture or acceptance
record. Fill those two fields only after root retains the actual complete manual
reference, then hash the final fixture bytes. No admission JSON or assumed
manual-approval booleans have been created.

[staging-map.json](staging-map.json) binds the actual three staged filenames from
`.tmp/control-final-e4/driver-staging.json` beneath
`/data/local/tmp/control-qa-active-recovery-20261124`:

| Role | Actual staged filename |
| --- | --- |
| IME driver | `run-ime-e4-v8-v1.py` |
| `--root-wrapper` | `root-wrapper-e4-v1.py` |
| `--run-interface` | `run-interface-e4-v1.py` |

The map retains exact bytes, hashes, source paths and the staging-receipt hash.
Its three names supersede the earlier rot1 proposals. Root reports them verified;
the retained receipt itself records successful uploads, UID0, byte counts and
hashes. Runtime owner/mode/no-symlink checks remain enforced. Existing
`run-headless-e17-v1.py`, `qa_recovery.py` and `control-floating-launch-v2.jar`
paths/pins are unchanged; no additional helper upload is performed or assumed.

The map's generated reference/fixture/admission/attempt names remain prospective.
Root must finish actual Settings fit, onboarding-state and unused-empty-editor
checks without credentials/autofill or qualification shortcuts. Home readability
alone is not all four admission approvals. If the geometry changes again, bind a
new current fixture rather than forcing the phone back to this example.

The Home task now exists: pre-launch QA-empty is historical. Before IME
instrumentation, root must establish **all QA tasks absent again**, using only
permitted normal UI/current ownership. Task8831 is an observation, not a cleanup
command or fixed admission target. Preserve externally adjusted/launcher-origin
tasks and hold when needed. Mint a fresh <=60s admission only after staging and
manual work; use current boot/focus/selected IME/rotation, explicit actual
approvals, final fixture hash and an unused attempt. Dynamic UIDs and installed
APK hashes remain driver checks. No instrumentation timeout, retry or automatic
task removal is added.

The [rot1 packet](../ime-rot1-staging-v1/README.md) remains unchanged historical
prospective evidence and must not be used for this portrait run. Driver ad4a6bc
and its original 22-check packet are also unchanged. `validation.json` contains
only focused local shape/rectangle and actual-staging-receipt binding checks;
`SHA256SUMS` seals this new packet. No CM/RD action, build or repeated driver suite.

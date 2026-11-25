# Actual 903 / observer06 manual fit, completed by root

Root reported completion at **2026-11-25 00:59 UTC**. This is a host-only archive
of the completed normal UI inspection and exact-task closure, not a workload
analysis or performance/production acceptance. The archiver did not view the UI,
call a device, replay an action, inspect the separate running Kuhn workload, or run
new tests.

The [root-authored fit receipt](receipts/lifecycle-root-admission-01/fit.json) is
preserved byte-for-byte, SHA256
`6567439ce8d809af2980b3b69a412b8e699597f4f32d29d3906f5ed68ca610b6`.
It binds signed app
`903efdfcfa1a6ef4c01ab0a161da31dfe3c228f211e714021a72945a17bfe51f`,
app source `bd555487b3c746c65006b606fe1dab2ac7197977`,
library `a0e6cc74e6a5b16e4a4717e614d08aadab02ba88`, and observer
`06fcdc3421bffbac24b8e434a33c5d3f2c23f0bec83feb21c8e4d9c8d869c03c`.

## Actual observations and receipt boundaries

| Item | Retained outcome | Evidence |
| --- | --- | --- |
| Owned UI | Task **37219**, activity **225448699**, window **d3aaadb**; 1000x1600 content, 421 dpi, rotation 0, display 0; rect [40,300,1040,1900] | Original `owned.json`; nine reduced guard snapshots |
| Home | Root viewed readable Home and selected Settings from the exact new image | Home capture, root selection receipt, fit observations |
| Settings | Root viewed upper Settings and lower Settings after a normal scroll | Upper/lower capture receipts, actual lower XML hash, fit observations |
| Editors | Tunnel ID and Runtime key remained empty hint editors; no credentials entered | Root observations; reduced XML text alone does not establish empty-versus-hint semantics |
| Apply changes | `enabled=false` | Actual lower XML button; root fit `apply_disabled=true` |
| Request notifications | `checked=false` | Actual lower XML checkable view; root fit |
| Notification permission | Prior normal Notifications Allow preserved | Root observation and fit; no permission action performed by archiver |
| Closure | Exact task 37219 closed; caller restored | `closed.json`; target/observer/focus/IME/external-activity samples equal baseline |
| Public closure guard | Device identity and production public samples equal | Scope of pinned engine's `unchanged` comparison; full private baseline remains RD |
| Retained limitation | Upper `/dev/tty` hierarchy output was only a 33-byte acknowledgment | Original terminal receipt and reduced acknowledgment |
| Actual XML | Root used unique normal dump `/data/local/tmp/control-usb-bd555-fit-20261125-001.xml`; retained XML is 27,862 bytes | Original dump/read command markers and terminal receipts |

The original structural receipts retain `onboarding_complete=false`,
`unobscured_fit_verified=false`, `manual_visual_fit=false`, and
`hierarchy_semantics_reviewed=false` where originally recorded. These are not
rewritten into visual conclusions. Root's later fit record separately attests
onboarding completion and the actual Home/Settings observations.
The closure receipt retains `private_data_preservation_claimed=false` and
`visual_fit_claimed=false`; sampled restoration does not prove private-data
preservation. Preserved `*.unknown.json` files are pre-dispatch markers paired
with terminal receipts, not instructions to replay their commands.

## Raw evidence retained on RD

Base:

```text
/mnt/downloads/dev/ai/control/.worktree/e4c20fb-final-rd/.tmp/usb-qa-e4-20261124
```

The archived evidence comes from these completed directories and the exact fit file:

- `bd555-observer06-normal-fit-01/`
- `bd555-observer06-settings-click-01/`
- `bd555-observer06-settings-view-01/`
- `bd555-observer06-settings-lower-view-01/`
- `bd555-observer06-owned-close-01/`
- `lifecycle-root-admission-01/fit.json`

| RD-relative raw artifact | Bytes | SHA256 |
| --- | ---: | --- |
| `bd555-observer06-normal-fit-01/home.png` | 1,959,105 | `2b2d1f5cc117e936c8d6613b46772e7c3f6d527ad9d04a4e7b665aabdbbca966` |
| `bd555-observer06-settings-view-01/screen.stdout` | 1,655,875 | `a7110906948a76aa568715bccdd00eccd17ddefa572db847cca51da593138ddf` |
| `bd555-observer06-settings-lower-view-01/screen.stdout` | 1,895,526 | `262936b59bac9b50423d74b3824cd29de87c7fba660f742710e6de9d1810bce0` |
| `bd555-observer06-settings-lower-view-01/hierarchy.stdout` | 27,862 | `be64aaa2e4891315b402adf5a4513857b921f049e3422edd2aea0db5cac8638f` |

Full screenshots, full XML, raw projections, contexts, and private baselines stay
on RD. [evidence-index.json](evidence-index.json) records sizes and SHA256 for all
70 source files, with explicit archive paths for the 21 compact receipts copied.
Nothing was deleted or rewritten on RD. The recorded root-selected coordinates
and task identify this completed attempt only; this archive is not a RUN packet.

## Archive contents and integrity

- [root-observations.json](root-observations.json): attributed root observations
  and the reported completion minute.
- [guard-and-closure-reduced.json](guard-and-closure-reduced.json): nine retained
  task/focus/geometry/IME guard snapshots and closure equality results, without
  exporting private baseline values.
- [settings-semantics-reduced.json](settings-semantics-reduced.json): selected
  editor/button/notification XML attributes and both hierarchy acknowledgments.
- `receipts/`: 21 verbatim files, including 11 drained shell terminal receipts
  with exit 0 and empty stderr, four lower-view command markers, and root's fit.
- [archive-integrity.json](archive-integrity.json): host copy-integrity checks;
  21 receipt byte hashes and all six fit evidence references matched the RD index.
- `SHA256SUMS`: integrity manifest for this compact archive.

The [prior source-preparation packet](../20261125-usb-903-normal-fit-prep/RUN.md)
at commit `be99c0de54eb920c99a1100133899039ab3ee7dc` remains historical preparation
evidence. Its pending-at-preparation status is superseded for this manual fit by
the root-authored receipt archived here. No source, driver, app, or policy change
is part of this commit. The separate workload's outcome is outside this archive.

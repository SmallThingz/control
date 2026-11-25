# Normal-input pair: app-only replacement packets

Preparation only. Root alone may execute later for the normal-input pair. No
admission has been generated. Nothing here launches an app, changes an observer,
clears data, grants permissions, retries an install, or accepts performance.

Host namespace:
`/mnt/downloads/dev/ai/control/.tmp/normal-input-app-updates-20261125-v1`

| Direction | Wrapper SHA256 | Profile SHA256 |
| --- | --- | --- |
| `to-baseline` (903 -> eae) | `32d278a2906deb54fbbf5eec0ba8df8a3a6a91c77a8c2d92d970655977b3f702` | `85b0821ded559f3977416cbea0d54791540d175ed6061f4ac632a08821c6519d` |
| `restore-903` (eae -> 903) | `d35ac28cdc92c8d3e6b77c96f8612deb1dc1097c5665e5027ea6796ad59eabdd` | `16882e7e616eecca12d613af56b4cb9c353385b71222a3fd6665321a76bd6bf1` |

Each direction contains `app_update.py` and `profile.actual.json`. The normal
command is the existing phase interface, with **one explicit phase at a time**:

```sh
python3 -B "$U/$D/app_update.py" "$PHASE" \
  --profile "$U/$D/profile.actual.json" \
  --admission "$ROOT_FRESH_ADMISSION" --state-dir "$ROOT_UNIQUE_STATE"
```

Root sets U to the namespace above, D to exactly one direction, and PHASE to
`check`, then `stage`, then `install` only after reviewing each actual outcome.
Use distinct new private state directories for the two directions. Each phase
requires its own fresh root admission; this packet supplies no admission files
or admitted environment values. The existing host freshness window governs
dispatch, not workload duration. A held or unknown outcome is retained, with no
automatic retry. The reverse packet is not an automatic rollback: it requires
the actual eae predecessor and a separate fresh root admission.

Admission schemas are `control-usb-normal-input-to-baseline-admission-v1` and
`control-usb-normal-input-restore-903-admission-v1`. All other admission fields,
four checks, transport binding and public environment checks remain the same as
the retained app-only source. Root's previous phase helper must use the chosen
wrapper's OLD, source/profile SHA, admission schema and a new state path. Its
live observation must describe the actual predecessor; do not reuse old samples.

Both directions preserve QA UID11519, observer06 UID11522 and production UID11316.
Observer SHA is `06fcdc3421bffbac24b8e434a33c5d3f2c23f0bec83feb21c8e4d9c8d869c03c`
(836385B), source3d8c/librarye17. Its producer buildtarget e4/f233/e17 remains
distinct from the two runtime apps. Both apps are code36, same QA52 signer,
non-debuggable, non-testOnly and historically shell-profileable. The only device
installation command remains normal `pm install -r --user 0`; no downgrade flag.
No backup/data reset/migration or private-state equality is claimed. Normal
baseline fit and persistent-state behavior still require actual observation.

Baseline is exact eae025ec... /34339701B, source058abc/library2ad480. It is the
retained QA packaging/endpoint-isolation adaptation over f84da, not unmodified
upstream. `baseline-metadata/` contains byte-exact audit21e05, verifier9ee9,
identity1fec and historical provenanceb089. There is no invented modern signing
receipt. The unused364e harness marker in identity remains historical; only06 is
preserved. Restore uses exact903efdfc... /34568537B, sourcebd555/librarya0e6 and
actual signing receiptab9b/audit081e at their existing canonical RD paths.

`binding.json` pins the existing accepted903/06 two-app proof4972, binder38e,
resulte251 and both links. Candidate remains903; baseline remainseae. No proof
replay, relabeling or runtime/performance claim. Five hidden SDK methods and the
old baseline compiled-configuration gap remain explicit. The new903 strict
performance failures are unchanged by this installation preparation.

Source reuse: all six guarded nested callbacks are AST-identical to the actual
successful747 app updater after the observer error-label change. All remaining
functions normalize to retained1f5 app-only source except baseline `prepare()`.
That single validator admits the exact baseline profile and reads its actual
historical receipt format. Restore `prepare()` is unchanged. `source.patch`
records all constant/schema/path and validator differences. Fourteen focused
offline controls passed (0.114s); no engine phase or device suite was rerun.

`host_readback.py` checks only host bytes and both `prepare()` calls with network
and engine-module loading forbidden. It stream-hashes the two existing host APKs
and reads the five existing proof files, without changing or replaying them.
Its separate `host-readback.json` is host readiness, never install acceptance.

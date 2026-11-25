# b4 ordinary four-input frame trace — root-operated preparation

Status: host preparation only. Target is signed QA
1037856f948024f5040f8ac4d6b29741d91a9a0f9b23a49bfbf747bd7a55d2c8,
34552153 bytes; source b4d1fae436b01b18ee74a29929b34837977dbbaa,
library d3aced695a49d193f32edfb9abb21236c5147bfc. Producer handoff SHA
444fa7017d5d465b47cf098dc3498bd309cb911e3ddda6fe5192d157dd373f49.
Mapping SHA 9b78dfa61b927678bff8fc71c3814e6814960dd58f1faf2b6ab552c1ded1c45a.

RD packet P=/mnt/downloads/control-usb-b4-ordinary-prep-20261125-01.
B=/mnt/downloads/dev/ai/control/.worktree/e4c20fb-final-rd/.tmp/usb-qa-e4-20261124.
Every new runtime name starts b4-planck-. Existing b13 sources/results are unchanged.
This packet does not install the app, run instrumentation, or admit its own execution.

## Fixed sources

| Entry | SHA256 |
|---|---|
| fit/driver.py | acb5d128bde1763648b7465360fc9e7e91a592ac1d3711519fe0c1b41a0e13b5 |
| fit/settings-close.py | 2f35c02e2ee1fe230b342d592c8d30185425d4e700253d06b6140a61956633b5 |
| root-b4-normal-fit-01.py | fa0350319dd4c9dbe90e4afa05a360fc389535b76ce2ab717c88c49eda32f02e |
| root-b4-continue-01.py | 1ba43d5ffcd83be59d5174bca681538d157d277dda79413894ede026e368542c |
| root-b4-normal-navigation-01.py | c92a4ea90ce3310f3d4a7680ecea821082d03a89867aa2223025f38395ed323a |
| trace-control.py | 6ed70f09d355a2941eaec786a306047bc4ffe3dda7179250b8a4313a26380eee |

The continuation's full pin is also in source-bindings.json and SHA256SUMS; those
machine bindings are authoritative. All six programs are exact literal-only
derivations, with all function/class ASTs unchanged. fit/driver.py is an inherited
guard dependency; **do not execute its standalone instrumentation entry point**.
The existing engine f6f85f45 and reader 6ef7fbb5 remain pinned at their historical
B paths. Observer06, UID11522, helper8ad, target UID11519 and
1000x1600/421/r0/display0 remain exact equality checks, not fallback assumptions.

## Fresh fit and binding, root only

After root's separately reviewed same-key update and shared-phone admission:

1. Confirm exact installed target/signing identity, no competing instrumentation
   or profiler, and fresh caller state. The boot equality retained in the trace
   controller is 0fb741cc-14ad-4b55-983b-835b55278692. Root must verify it in fresh
   admission; a changed boot holds for a separately reviewed binding update.
2. Run the fresh-fit helper once:
   `python3 -B "$P/root-b4-normal-fit-01.py"`.
   It performs the unchanged full identity guard, owned launch and Home capture.
   It creates B/b4-planck-observer06-normal-fit-01. No PID/task/window/caller
   from b13, Java02, or 3c16 is embedded or accepted as the new actual identity.
3. Root reads Home and derives EXPECTED as exact JSON hashes of the new
   before.json, guard.json, owned.json. Root selects SETTINGS_X/SETTINGS_Y from
   that actual image and binds HOME_SHA to its actual bytes.
4. Warm with the same existing Settings/Back sequence:
   `python3 -B "$P/root-b4-continue-01.py" settings "$EXPECTED" "$SETTINGS_X" "$SETTINGS_Y" "$HOME_SHA"`
   then `python3 -B "$P/root-b4-continue-01.py" back "$EXPECTED"`.
   Root reviews the saved Settings/Home images and binds WARM_HOME_SHA to
   B/b4-planck-observer06-home-return-view-01/screen.stdout.
   Full app/observer/production guards occur here, outside the measured inputs.
5. runtime.pending.json is intentionally unbound/false. It is a handoff checklist,
   not a bypass flag or executable admission. Root records the fresh context,
   caller, geometry, boot, image and selected point; actual process-before/after
   receipts below establish fresh PID/UID/birth/cmdline equality.

The original 90-second fresh-launch admission check is unchanged; it does not cap
the navigation workload or trace. Unknown launch outcomes require reconciliation;
do not automatically launch again.

## Unchanged trace phases and four inputs

One root-owned phase at a time; retain every original terminal/unknown receipt.

```sh
python3 -B "$P/trace-control.py" process-before
python3 -B "$P/trace-control.py" enable-stage
python3 -B "$P/trace-control.py" ready
# Only after actual ready=true:
python3 -B "$P/trace-control.py" start
# Only after actual start/owned PID acknowledgment:
python3 -B "$P/root-b4-normal-navigation-01.py" "$EXPECTED" "$SETTINGS_X" "$SETTINGS_Y" "$WARM_HOME_SHA"
# After known navigation terminal, even a failure: reconcile and promptly owned-stop.
python3 -B "$P/trace-control.py" process-after
python3 -B "$P/trace-control.py" stop
python3 -B "$P/trace-control.py" restore
python3 -B "$P/trace-control.py" restore-check
# Only after actual confirmed restoration:
python3 -B "$P/trace-control.py" export
```

The process-after observation is not a prerequisite for attempting the owned stop:
if it fails, preserve it and use the independently guarded stop/recovery path.
Unknown start/stop/navigation terminals are never automatically replayed.
Ready=false or restoration settlement may be followed by explicitly selected
read-only suffixed phases (`ready -1`, `restore-check -1`), with separate receipts.
Do not replay enable-stage/start/TERM/property writes to make a phase pass.
The existing recovery logic handles known failed startup or independently
confirmed absence after a successful PID acknowledgment; unknown startup holds.

Controller restoration behavior is byte-protected apart from labels/source path:
original raw false and all services stopped; enable=1; exact owned PID/birth/
cmdline checks before TERM; process exit and zero sessions; 0 then false; fresh
service settlement; restoration-confirmation SHA required before export.
The final birth check and numeric TERM are not atomic. Root exclusive ownership
and fresh observation remain required. No new service policy is introduced.

Trace outputs: B/b4-planck-normal-trace-01/export/trace.pftrace.
Navigation outputs: B/b4-planck-normal-navigation-diagnostic-01/{1-settings,
1-back,2-settings,2-back}. The method remains two cycles/four normal inputs,
display0, 500ms quiet before and after each input, structural guards around
each action, screenshots after each action, and no full APK hashing between
inputs. All trace frames, including guard/screenshot work, are retained.
Root visually reviews all four images; helper flags stay pending until actual
root observations are separately recorded.

Config: expected-config.pbtxt SHA
93408722979d1b523b8ce36882cc4975c18a8ed6c4dca643e062be84645c3e5e.
Only comment/session label differ from the actual b13 config. Same FrameTimeline,
gfx/view, scheduler events, on-demand process age, 16MiB buffer and file streaming.
No duration or file-size cap; no new data source, dependency or profiler.

After export and confirmed tracing restoration, root closes only the fresh owned
task with `python3 -B "$P/root-b4-continue-01.py" close "$EXPECTED"`.
A caller/external/instrumentation preservation hold stays a hold; no automated
baseline substitution, removal of foreign tasks, or blanket cleanup is provided.

## Offline comparison after genuine trace exists

analysis-reuse.json binds the retained two-query shapes and existing metric
functions. Historical PID/UPID/UTID/row IDs in those source files are examples,
not runnable bindings for b4. Derive fresh exact process/layer identities and
selected input/frame rows from the new trace, retaining unknowns and all rows.
No query/processor/metric reanalysis was run during preparation.

Compare whole b4/d3 with b13/a0, not isolated hidden-controller benefit. The
3c16 full instrumentation result is a different endpoint and does not supply
ordinary-input causal attribution. Structural completion, semantic review,
frame metrics and clock/ownership limitations remain separate; no old failed
gate is changed or reported as passed.

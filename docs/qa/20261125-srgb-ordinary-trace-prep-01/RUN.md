# 753 ordinary four-input frame trace — root-operated preparation

Status: host-only preparation, conditional on actual 753 full100 failure and root selecting this separate diagnostic. No current full100 outcome is inferred here. Target is signed QA
d3e8eef41bdec5c3f07b9323b3bad8417de0d38e781acd29c575086f9deee52f,
34552153 bytes; source 7530138778fd37429fe5d9f00834b32426edfd2e,
library 7e4b0c382d255d4251e60c81306c35a2eeb1977d. Producer handoff SHA
feec95a7798df9b21b41cb607db32777a6fec2a292077f3fe703d5c37fcb891c.
Mapping SHA 5d9d2bfe7d5ccd2135714a31baf73ddb2902b730a173fdc0ba34cd3d5835abf9.

RD packet P=/mnt/downloads/control-usb-753-ordinary-prep-20261125-01.
B=/mnt/downloads/dev/ai/control/.worktree/e4c20fb-final-rd/.tmp/usb-qa-e4-20261124.
Every new runtime name starts srgb753-pascal-. Existing b13 sources/results are unchanged.
This packet does not install the app, run instrumentation, or admit its own execution.

## Fixed sources

| Entry | SHA256 |
|---|---|
| fit/driver.py | 44f13ebb40a6ee48b550b03793bf3ee458d33912cf110fc29d8726df3d935390 |
| fit/settings-close.py | 1ce74978abd882452bc399ce1d0575c5bbe807dcff8dbe94740d88d0f7579e13 |
| root-753-normal-fit-01.py | a2fdb23cae891ebdf22aa684149a3533805d6b4ca72c860a80b0f24903ad39d7 |
| root-753-continue-01.py | 288e10dffd4e29bef9a2c2d615aee9e16f894019692222d6e80a9c64341034f6 |
| root-753-normal-navigation-01.py | 50ed60fc13ba61a95d13887f108ceece85384af94829a9bff77897f7f419f3a3 |
| trace-control.py | 2ceff3fbdec8233a2a38e9c45024457ebbb93e0db984bfca559981de97d4f23b |

The continuation's full pin is also in source-bindings.json and SHA256SUMS; those
machine bindings record the exact frozen bytes. All six programs are exact literal-only
derivations of the reviewed b4 packet, with all function/class ASTs unchanged.
Only source/hash/AST freeze review was performed; the prior host controls were not rerun. fit/driver.py is an inherited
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
   `python3 -B "$P/root-753-normal-fit-01.py"`.
   It performs the unchanged full identity guard, owned launch and Home capture.
   It creates B/srgb753-pascal-observer06-normal-fit-01. No PID/task/window/caller
   from b13, Java02, or 3c16 is embedded or accepted as the new actual identity.
3. Root reads Home and derives EXPECTED as exact JSON hashes of the new
   before.json, guard.json, owned.json. Root selects SETTINGS_X/SETTINGS_Y from
   that actual image and binds HOME_SHA to its actual bytes.
4. Warm with the same existing Settings/Back sequence:
   `python3 -B "$P/root-753-continue-01.py" settings "$EXPECTED" "$SETTINGS_X" "$SETTINGS_Y" "$HOME_SHA"`
   then `python3 -B "$P/root-753-continue-01.py" back "$EXPECTED"`.
   Root reviews the saved Settings/Home images and binds WARM_HOME_SHA to
   B/srgb753-pascal-observer06-home-return-view-01/screen.stdout.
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
python3 -B "$P/root-753-normal-navigation-01.py" "$EXPECTED" "$SETTINGS_X" "$SETTINGS_Y" "$WARM_HOME_SHA"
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

Trace outputs: B/srgb753-pascal-normal-trace-01/export/trace.pftrace.
Navigation outputs: B/srgb753-pascal-normal-navigation-diagnostic-01/{1-settings,
1-back,2-settings,2-back}. The method remains two cycles/four normal inputs,
display0, 500ms quiet before and after each input, structural guards around
each action, screenshots after each action, and no full APK hashing between
inputs. All trace frames, including guard/screenshot work, are retained.
Root visually reviews all four images; helper flags stay pending until actual
root observations are separately recorded.

Config: expected-config.pbtxt SHA
2cb4b5bd4ecfb9760dbc3a8c6ff26db9877898cb12210e21a132b04faff5209d.
Only comment/session label differ from the actual b13 config. Same FrameTimeline,
gfx/view, scheduler events, on-demand process age, 16MiB buffer and file streaming.
No duration or file-size cap; no new data source, dependency or profiler.

After export and confirmed tracing restoration, root closes only the fresh owned
task with `python3 -B "$P/root-753-continue-01.py" close "$EXPECTED"`.
A caller/external/instrumentation preservation hold stays a hold; no automated
baseline substitution, removal of foreign tasks, or blanket cleanup is provided.

## Offline comparison after genuine trace exists

analysis-reuse.json binds the retained two-query shapes and existing metric
functions. Historical PID/UPID/UTID/row IDs in those source files are examples,
not runnable bindings for 753. Derive fresh exact process/layer identities and
selected input/frame rows from the new trace, retaining unknowns and all rows.
No query/processor/metric reanalysis was run during preparation.

Compare whole 753/7e with retained b4/d3, without isolated patch attribution. The
3c16 full instrumentation result is a different endpoint and does not supply
ordinary-input causal attribution. Structural completion, semantic review,
frame metrics and clock/ownership limitations remain separate; no old failed
gate is changed or reported as passed.

Exact new APK, R8 mapping, configuration and public signing files remain in their canonical producer paths in source-bindings.json. host-input-verification.json records actual stable RD hashes from this preparation. No APK/mapping payload copy or device-capable module import was needed. The native CPU controller and outline proposal are outside this packet. No trace, fit, runtime admission or performance acceptance is preclaimed.

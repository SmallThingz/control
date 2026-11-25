# Actual 753 native sampling and four navigation inputs

**The retained capture proves target userspace sampling works. Its clearest performance lead is substantial main-thread work after Settings' input handler returns. It does not justify a new product patch or a performance pass.**

Exact app source `7530138778fd37429fe5d9f00834b32426edfd2e`, library `7e4b0c382d255d4251e60c81306c35a2eeb1977d`, signed QA `d3e8eef41bdec5c3f07b9323b3bad8417de0d38e781acd29c575086f9deee52f`. Trace SHA `2cf7ae6c604327f35c687b0a098b16a02d8c3d41e1c35e5b38a29403362c5d68`, 6,320,232 bytes. Two pinned v49 queries completed once each with unchanged trace/processor hashes. Subsequent calculations use saved rows, plus one bounded raw protobuf walk for skip/error accounting. No device operation, capture, build or test occurred in this analysis.

## Actual sample coverage

All 70 imported samples belong to fresh QA PID12032, UID11519, process start940746850000000ns, UPID127. Independent before/after retained process receipts match byte-for-byte. Main UTID370 has17 samples; RenderThread UTID412 has37; other app threads have16. All70 have callsites. One RenderThread sample has `invalid_map`, retained with its partial stack. RenderThread has nine unnamed leaves and16 samples with at least one unnamed frame.

The raw trace contains43,592 perf records:70 target records with no skip reason, and43,522 `NOT_IN_SCOPE` records, all outside the target. This reconciles v49's `perf_samples_skipped` counter; it is not43,522 lost target samples. No raw kernel-lost field17 or producer-event field19 appears. The mechanical decoder's `UNRECOGNIZED_OR_ABSENT` label on70 records means their optional skip reason is absent, not unknown ownership. [Wire accounting](evidence/wire-accounting.json) preserves that distinction.

Trace span is54.434956926s. Sampling was configured at100Hz, SW_CPU_CLOCK, fresh target PID only, userspace DWARF, no kernel frames. There are26 mapping rows,21 with nonempty trace-reported build IDs. Matching external ELF binaries were not supplied or verified; native symbol names/demangling alone do not establish complete symbol coverage. The separate symbol table is empty although many frame names are present. Cumulative per-CPU counter values are not used as sample weights or target CPU time.

## Four input intervals

These are the same retained ordinary metrics, with fresh IDs and input brackets. Times are milliseconds; exact values and rows are in the [decision brief](evidence/decision-brief.json) and [full summary](evidence/summary.json.gz).

| Input | Handler wall | Post-handler wall / Running | First doFrame wall | First draw wall | Surface end minus expected end |
| --- | ---: | ---: | ---: | ---: | ---: |
| Settings1 | 21.114 | 21.747 / 19.012 | 14.645 | 9.199 | 50.420 |
| Back1 | 12.674 | 0.117 / 0.117 | 5.488 | 3.461 | 12.373 |
| Settings2 | 16.254 | 11.036 / 10.107 | 10.409 | 8.574 | 28.332 |
| Back2 | 9.480 | 0.085 / 0.085 | 3.428 | 2.138 | 3.883 |

All70 app actual frames have one exact expected match by process/layer/surface token and are retained:7/28/7/28 across the four windows. Each first frame has an app-deadline-miss label; the Back first frames also carry prediction-error labels. The other66 carry Buffer Stuffing. The first Settings outer doFrame explicitly resynchronizes in a nested slice; its original exact surface token remains the join key, not a substituted nearest token.

The Settings handler-to-first-frame spans are42.861/27.290ms, including38.752/25.486ms Running. First-frame measure+layout is1.416/0.481ms. Thus layout alone does not explain these Settings delays. Back's extended windows show RenderThread Running137.689/128.840ms and28 surface frames each, but those window totals include later animation/queue work and cannot be assigned to the first frame.

All main-thread selected-window state durations are covered. RenderThread retains61.596ms uncovered at the first window and97.452ms at the last; two unfinished scheduler rows remain recorded. `S` is sleeping, not evidence of harmful blocking. Nested slice durations overlap and must not be summed as independent work.

## Literal stack evidence and next source work

Exact753 R8 mapping SHA `5d9d2bfe7d5ccd2135714a31baf73ddb2902b730a173fdc0ba34cd3d5835abf9` was verified from the sealed mapping gzip. Samples have no source line numbers: all merged/inlined method candidates remain possible. [Selected symbol evidence](evidence/selected-symbol-evidence.json.gz) preserves raw stacks and relevant mapping rows; full symbolization remains on RD.

- Sample4, ts941204350916330, is in the first Settings post-handler gap. It includes `NativeLabeledTextField.setEditorEnabled`, enabled/drawable-state repaint work, `PhoneActivity.i` and merged `of.run` under `Handler.dispatchMessage`. Mapping includes `bindTunnelCredentials` and the posted credential restoration path. Sample5, ts941204360916945, in the same gap includes `TargetAvailability.canUse/effective/sessionTargets`, `PhoneActivity.l0` and `of.run`.
- Actual753 `PhoneActivity.kt` lines1239–1242 restore values then bind a provider. The guarded posted `readTunnelInputs` callback at1269–1285 restores both providers at1279, reconciles retained provider/credentials at1280–1283, then calls `render()` at1285. `bindTunnelCredentials` is1189–1232; render calls browser/request, theme and tunnel renderers at1739–1741 and availability work at1748 onward. The worker-side credential I/O remains off-main.
- Sample37, ts941217400919792, is in the second Settings post-handler gap. `fstatat → Files.readAttributes → qj.y` maps uniquely to `CommittedPhoneSettings.markerPresent`, `ControlSettingsTransaction.kt`29–37. `p1.a` contains `AgentRequestSettings.snapshot` and committed-settings read inlines. Its merged callback stack differs from `of.run`; it is not proven to be the credential callback. The rollback marker's conservative checks are correctness work and cannot simply be skipped or cached.
- Main samples also show text drawing, selection/indicator work, Back accessibility visibility propagation and IME dispatch. Two main and five RenderThread stacks include atrace routines, making tracing overhead visible. RenderThread has Skia text/GL-program/RenderNode/BufferQueue and Mali-driver frames: these are CPU samples, not measured GPU execution time.

Pascal received the literal sample/source handoff and owns the new source audit. The scoped recommendation is to prove whether unchanged live setters/rebinding in the Settings callback and immediate render can be avoided while preserving both providers, client-token state, retained drafts, editor selection/composition, errors, reentrancy and accessibility. This capture supplies a location to investigate, not proof that removing a bind is safe. No whole credential loop deletion, rollback-check bypass or new implementation is proposed by this analysis.

## Boundaries and retained history

Only17 main-thread and37 RenderThread samples exist. Counts are not full CPU percentages, per-method durations or causal patch shares. There are69 samples inside the declared windows and one outside; that sample remains included. Input bounds use `/proc/uptime`10ms truncation and an after-endpoint+10ms uncertainty; the analytical window extends500ms. This is an analysis interval, not a capture/workload cap. Temporal input/frame association is not a causal input token. Machine ID is null; boot identity is external root provenance. Process end timestamps are null, not inferred exits. The exact app layer is retained, without independent window-to-layer generation certification.

Native sampling changes overhead relative to prior ordinary-only recordings. This is not a paired causal comparison, original100×3 workload replacement, campaign acceptance or proof of GPU limitation. The original failed budgets remain unchanged. `config_write_into_file_no_flush` and DISCARD warnings remain; absence of reported kernel losses is not completeness proof. All unknowns, raw skip records, full query outputs, stack tables and trace stay on RD.

Root's lifecycle/input/closure archive is separate commit `4ef858e521f42f13cadc4582fafa6ac2ca231506`; no closure or device-observation result is recreated here. One local summary-file preparation failed before execution due to a path expression; its receipt is retained and corrected using saved rows without a query rerun. An archive materialization command exceeded the exec argument limit before process creation; the same retained transfer chunks were then written separately. [Validation](validation.json), [original descriptors](original-descriptors.json) and [completion](evidence/completion.json) bind the retained outputs.

RD analysis: `B/native-cpu-753-normal-trace-v5-01/planck-native-analysis-01`, where `B=/mnt/downloads/dev/ai/control/.worktree/e4c20fb-final-rd/.tmp/usb-qa-e4-20261124`.

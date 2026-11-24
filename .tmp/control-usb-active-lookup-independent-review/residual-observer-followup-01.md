# Residual observer review: source proposal only

The smallest follow-up is one local `SemanticSnapshot` in the existing post-key
Apply/Undo predicate. No Java, APK, driver, workload, gate or device change was
made by this review. There is no demonstrated new-observer CPU hotspot or speedup
claim here.

## Verified outcome and evidence boundary

Independently read the retained RD result/retrieval and rehashed them plus the
strict report; the later local small copies match:

- `result.json`: `730e9ce7a1882f475fcae81bb01a0c332540a9249f907e76b7e4ec68c03d365d`, 19,844 bytes.
- `strict-attempt.json`: `871123298e98bb0abe1d77cec18769c006b814ed275b108696e05a93ac76b84a`, 292,815 bytes; kept on RD.
- `retrieval.json`: `408ba17e84ee86ed4f2123c415a38905b0c72828b49b891642a738c33009f4bf`, 2,906 bytes.
- Label correction: `6b33d3c6411365012d9f7c0d58ed12315c960078a9d9770c7f6138c0f87c4cb4`, 552 bytes. The actual function is `analyze_recordings.compare_block`; original result bytes remain unchanged.

The run reports two JUnit passes in 147.619s, all three 100-cycle blocks, 4,522
rows, 2,793 frames and 301 snapshots. Its structural issues/failures are empty;
recorder loss, unknown timeline IDs and duplicate IDs are zero. Block frame
counts total 2,791, with two additional unattributed callbacks retained globally.
The unchanged analyzer records that count and checks global drops/duplicate IDs;
it does not automatically fail on a nonzero unattributed count. The recovered
component payload below also retains both full records with `run_id:null`.

| Block | p95 overrun, ms | p99 overrun, ms |
| --- | ---: | ---: |
| Navigation | 35.696122 | 44.709916 |
| Editing | 9.217706 | 14.240383 |
| Theme | 10.007280 | 23.475171 |

Every p95 exceeds zero. At the recorded 60Hz, only editing p99 fits the
16.666667ms limit. Structural cleanliness is not performance acceptance. These
are unpaired diagnostics with different observers, including observer work and
scheduling; they establish neither app-only causality nor a campaign result.

The exploratory component output was initially unavailable; quick text values
were excluded until the owner recovered the complete original successful tool
output (reported chunk-46840, exit0, 0.184547s). Independently rehashed/read
`/workspace/control/.tmp/control-usb-frame-diagnostic/lookup-01-components.json`:
`6be6af7a8d14007f89d368f8a691a60f871bd7704d703a4d2def26aa48bd9d1a`,
95,240 bytes. Its four input pins agree with the verified strict report, all eight
run frame counts/p95/p99 match, and both outside-run records explicitly have
`run_id:null`. This is review of retained output, not a component rerun.

Preserved source `410ce5c65c217c1f7504de44da4729217cc79429ebb7e0844f2197d97bb94c36`
failed its all-frames-in-runs assertion (receipt
`ee2c29b08d398cd3b64714b77d9b4144c220a1f64c246eeb737b6ab2b815babf`).
The accounted source `1de8a43e64742a0277fd2cfb349b88a84e54fbd6e8aceb24d7a703a8c4b53213`
changes only final accounting and retains complete outside-run records; its
three functions and run-loop AST are identical to the original component
algorithm `8a30d4423ca50fe1e69d0c3e33bf32f72af920ef4143184adcfff40bf7437642`.
The failed assertion remains false in the final result; 2,791 + 2 = 2,793 is
explicit, with no reassignment or deduplication. No result was reconstructed.

Recovered interval evidence is consistent with a bounded investigation:
after-key contains 82 missed frames among 191 and unknown-delay p95 31.830654ms.
This interval also includes fresh Undo reveal/admission and other app/observer
work or scheduling; it does not isolate the post-key predicate. Navigation has
100 misses in the Settings action-to-draw interval and 66 after its draw marker;
neither interval identifies which code consumed time. Active unknown-delay p95
is 30.014378/20.749023/16.212098ms for navigation/edit/theme. Component quantiles
refer to different frames and must not be summed. Only one navigation miss, and
zero editing/theme misses, has GPU duration alone above its frame deadline; this
does not establish CPU-only causality or exclude RenderThread involvement.

## Exact source basis

Compared the retained source with Git observer commit
`adffb568dc02518e9e5538bf7fd04a9063756d4e`:

- `ControlPhysicalPerfTest.java`: `3d46e187977a15039999dec942a086839ec2e47f38a74f42687a6a216ffd3524`, 47,194 bytes.
- Unchanged `ControlPerfMetrics.java`: `1a48573b8f0c51318f9b4f3cceeb53e382780e9c160e81525811232322cc851e`.

Use the frozen source under the sibling
`control-observer-batched-lookups-v1/source/app/src/androidTest/java/dev/aicore/app/phone/qa/`
or `git show adffb568:<path>`; the root app checkout is not this observer source.

At PerfTest lines 186-187, the main-thread predicate after the key edit performs
`enabled(find(APPLY, false)) && enabled(find(UNDO, false))`. With Apply enabled,
this performs two standalone tree searches in the same predicate. The existing
snapshot helper is at lines 416-448; `enabled()` at 548-553 creates its own fresh
node. The gate executes once per completed edit cycle, thus 100 times in the
retained complete workload. This is a source-level redundancy, not a measured
share of CPU cost.

## Proposed minimum delta, not applied

Inside that existing `main()` lambda, immediately after `owned()`, create one
local `SemanticSnapshot`. Replace only those two `find` calls with
`snapshot.find`, retaining the exact `enabled(...) && enabled(...)` expression,
error text and return. No new helper or change to the collector is needed.

Keep Apply resolution/ambiguity first; do not resolve or validate Undo unless
Apply's fresh enabled read succeeds. Keep separate fresh enabled nodes and
recycling. Do not retain the snapshot across this predicate, an action, a draw,
a poll or another main-thread turn. This uses the same stable-main-turn semantic
assumption as the reviewed batch helper; arbitrary side-effecting accessibility
providers are not claimed equivalent.

This reduces two tree traversals to one when both queries are reached. It does
**not** guarantee fewer node creations or lower runtime: standalone `find(false)`
skips EditText node creation, whereas the mixed-type snapshot collects all shown,
attached view types and allocates semantic records. Missing/disabled Apply may
already stop after one old search. Net cost needs actual evidence.

If this narrow change is later authorized, focused source-derived controls should
cover Apply missing/disabled with invalid or duplicate Undo left unobserved;
Apply ambiguity before Undo; enabled Apply with missing/disabled/duplicate Undo;
fresh second enabled-node values; and changed state between separate predicates.
Count one collection plus reached fresh enabled reads, not one total node read.
No such candidate controls or build were run here.

## Deliberately outside the proposed delta

The theme predicates at lines 200-203 also combine searches, but are outside this
minimum proposal. Navigation `home()` and `emptySettings()` already batch their
state queries. `reveal()` obtains a fresh target and retains it through ownership,
visibility and enabled admission; caching across mutations or silently retargeting
would change the tested contract.

`owned()` also calls `readyActivity()` and then `assertOnlyBaseWindow()`, which
calls `readyActivity()` again (Runner 270-284). Those calls validate window state;
`floatingState()` builds a Bundle and reads current window/display/configuration.
This is a possible profile lead, not permission to remove a fresh guard. Keep it,
the real draw marker ordering, all actions, sleeps, samples, snapshots and metric
gates unchanged.

A finite CPU sample of the exact new observer could distinguish remaining
semantic collection, these guards, app work and RenderThread work. On-CPU samples
alone cannot explain blocking or descheduling. Such a sample is a separate
root-operated diagnostic and must not cap or change the full workload. No new
sample, build or observer revision is authorized by this note.

# b13 Java method attribution, capture02

The actual b13 wall-clock ART sample exposes repeated main-thread rendering and
credential binding, plus selection-contrast work before drawing. It does not
measure CPU utilization, associate methods with frame overruns, or establish a
speedup for a later build. No product change follows from this analysis alone.

| Closed sampled main-thread region | Intervals | Inclusive wall ms |
|---|---:|---:|
| PhoneActivity.render | 8 | 71.667 |
| Input/showScreen-ancestry render subset | 4 | 31.679 |
| Posted-callback render subset | 4 | 39.988 |
| PhoneActivity.showScreen | 4 | 36.500 |
| PhoneActivity.bindTunnelCredentials | 11 | 31.687 |
| NativeSelectionForeground.prepare | 14 | 19.569 |
| Choreographer.doFrame | 25 | 119.500 |
| ViewRootImpl.performTraversals | 24 | 106.333 |
| ViewRootImpl.performDraw | 22 | 72.039 |

Rows nest and overlap; **do not add them**. Counts are reconstructed sampled
intervals, not exact invocation or frame counts. The requested 1000-us wall
sampling can miss short calls and merge adjacent identical stacks.

## Concrete source links

1. In exact e990 PhoneActivity.kt, `readTunnelInputs` posts a guarded completion
   at lines 1269–1285. It restores both providers via `restoreTunnelInputs`
   (1239–1242), which binds each, then calls `render`. The latter reaches
   `renderTunnelSettings` (1527–1545), which binds ChatGPT again at 1537.
   Two sampled merged-callback segments contain binding for 6.875/6.523 ms before
   render for 9.783/14.890 ms, with another binding interval of 2.302/2.606 ms
   inside those renders. This supports investigating repeated ChatGPT binding.
   **It does not justify removing both-provider restoration:** Cloudflare is
   not rebound by that render method, retained drafts can be reconciled between
   the two steps, and the merged R8 callback lacks source-position identity.
   Preserve the foreground, screen, revision, draft, editor and security behavior
   in any independently justified change.

2. Exact a0 NativeSelectionForeground.kt invokes preparation from onPreDraw
   (37–67). Retraced actual parent chains reach
   `selectionForegroundWithIndication`, `selectionInkForLuminanceRange` and
   `srgbLuminance$channel`. The latter two account for 7.146 and 3.980 ms of
   sampled self wall intervals. NativeSelectionInk already caches all four
   surface/fill/preferred/indication inputs (156–167). SelectionContrast.kt
   (118–140) checks each opacity prefix to preserve contrast, and its channel
   conversion (88–93) computes a power function from an eight-bit channel.
   An invariant 256-value channel table is a possible narrow library experiment,
   only after exact numeric/contrast equivalence and initialization costs are
   addressed. No cache patch, alpha-prefix shortcut, or benefit is established.

3. All six sampled Linux.access leaves (7.480 ms total) descend through
   ContextImpl preferences/noBackup path resolution. They do **not** demonstrate
   RootShell filesystem scans. Sampled Binder leaves include battery-optimization
   queries (4.855 ms) and Termux installation launch-intent queries (2.766 ms);
   the latter do not demonstrate Chromium browser enumeration. These are
   synchronous main-thread observations, not total syscall/IPC counts or proof
   of the largest bottleneck.

## Decision and smallest next action

Keep the already-dispatched b4d1fae/d3 build separate and assess it with the same
ordinary navigation/frame method when root admits it. This b13 sample cannot
quantify the hidden-controller guard's effect. Do not stack another patch before
that comparison. If render work remains material, first inspect whether the
*initial ChatGPT bind only* can safely be deferred to the already-required final
render; source equivalence must cover retained drafts, selection, editor state,
and exceptions. Selection-contrast arithmetic is a separate library-owned
candidate, not permission to skip its contrast checks.

Java sampling does not resolve native RenderThread cost. It is not evidence for
a GPU bottleneck or a native fix. A separately admitted native sample remains an
option if native attribution is the unresolved decision after ordinary tracing.

## Exact scope and limits

- Trace: 200005 bytes, SHA256
  `abf6105757d2236f6411e49ff43e069200bb0fa5a79e0a193ad5c8ada40f2386`.
- Target: b13 APK / e990 app / a0 library, not 3c16 or b4d1fae.
- Root validation was read, not replayed: complete ART stream, 3305 slices,
  errors empty. One analysis extraction and two bounded R8 commands completed
  successfully. The first R8 input was a flat symbol lookup, **not a stack**;
  the second used actual recorded parent chains.
- All 3305 extracted rows remain on RD. 3211 have closed durations and 94 remain
  unfinished. No unfinished frame is synthesized or dropped. Closed-parent
  self-interval validation found zero containment/track/unfinished-child issues.
- Inclusive times overlap. Self intervals subtract the union of direct closed
  child intervals, not CPU time. NativePollOnce alone has 28680.762 ms of sampled
  self wall time, so treating this capture as a CPU-share denominator is wrong.
- ART logical thread IDs are not Linux TIDs: decoded threads have no process
  UPID association. Process attribution rests on the root-bound profiler capture.
  RenderThread Java rows do not establish native stack coverage.
- No validated BOOTTIME conversion exists. There is no join to the four input
  uptime intervals, FrameTimeline tokens, sched states, or a prior trace.
  Sampling perturbs execution and provides no full-call or sampling-loss census.
- R8 merged/inlined aliases remain in the retained mapping inventory. In
  particular, the retracer's openBrowser lambda label must not be interpreted
  as an actual browser action; the synthetic mapping contains alternatives.
- No deadline/budget change, functional coverage removal, performance acceptance,
  causal old/new comparison, device operation, new test suite, build or download.

The compact [summary](summary.json) contains source hashes, row IDs, thread
accounting and the complete RD artifact inventory. [Source anchors](source-bindings.json)
bind exact app/library bytes. Compressed selected chains, actual retrace input/
output, terminal receipts, and the exact executed scripts are included. Large
all-row/aggregate/mapping artifacts and the ART file stay at the RD paths in
summary.json; Newton's immutable capture archive ac616eb5 remains separate.

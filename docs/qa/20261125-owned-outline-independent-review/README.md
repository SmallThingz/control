# Owned outline: independent source review

**Exact correction `40b5aaf710af213eee30a5b2da619ee18d1e5da7` is CLEAR for source and retained host regressions, with the limits below.** Original `93bea5f` and evidence `1d316d1` remain uncleared standalone. This compact archive preserves the review sequence without rerunning tests or modifying library sources.

| Record | Exact bytes |
| --- | --- |
| [Original finding](evidence/original-93-finding.json) | SHA `651eac97c0cb5c8153dff24a1e5f9a261ca323a9bc7784c5db5a6d3248f58b62` |
| [Final correction review](evidence/fixed-40b5-review.json) | SHA `d67e4bcbedd172701bd92313789f91d27d34042c6252d63da0d6ec1733775279` |
| [Floating-execution addendum](evidence/floating-gap-addendum.json) | SHA `1103539e89ae752eb39f7c54e6042fbf5814b9311aa571e318da956c8c4a2bf0` |

The original optimization stored the last layout key without tracking later outline refreshes. Density1/layout → density2/explicit outline refresh → density1/layout could leave the delivered radius16 outline while the cache matched radius8. A failed custom-to-owned setter could likewise retain a custom radius3 outline. The [original production delta](evidence/original-93-production.diff) remains unchanged.

Newton's [six-line correction](evidence/fixed-40b5-production.diff), direct parent93bea5f, clears only the queried button/content key at the start of the owned provider callback, before density/radius reads. The existing layout helper commits only after successful invalidation. Direct queries, external refreshes and callback failures therefore cause a conservative next-layout refresh. All other production bytes match93. Production SHA `fab0ce61e97f3be95abfabf543db7a8400b1b58749daa92cb7a65c99b8bdacac`; Android test SHA `c8d6e0483cac452b6a4266ccd27d7c3790a6ed05b4520fa2007f7c150ce2fd80`.

The final review independently checked105 source, commit, manifest, generated-fixture and log bindings. Retained candidate results are15 cases/70 assertions passed; the exact parent compiles and fails10 cases, including both delivered-outline regressions on both targets. Clearing after the callback compiles and fails the two setter-exception cases. These are meaningful negative controls, not a renewed acceptance of93. Original32-assertion/six-mutant evidence remains historical and was not rerun.

## Limits and execution boundary

Five mounted Android methods are **COMPILED, NOT_RUN**, against historicale17 APIs. Their `withButton` uses `startActivitySync(NEW_TASK)` without the user's required floating execution contract. Newton owns the source-only protocol assessment. Production source clearance does not clear this mounted execution path. Root separately authorized Helmholtz's exact40b5 QA/release build; no build result is asserted here.

Newton subsequently committed the docs-only floating proposal as `805f98385fac6261186ac9e0c1f41db26b4c836d`. Its two committed files are hash-bound in [floating-proposal-handoff.json](floating-proposal-handoff.json). The proposal uses one externally admitted floating host for the five-method run and eight isolated button fixtures. It requires a fixture-specific runner, helper and sealed fixture identity; implementation remains pending root's protocol selection. This archive records the handoff, not an independent protocol clearance or mounted-test result.

Host doubles model callback-before-delivered-outline assignment. They do not establish Android RenderNode pixels, scheduling, accessibility event delivery or speedup. Arbitrary reentrant/side-effecting Density getters and subclass invalidation overrides remain outside the scoped equivalence. Filled-button elevation still performs its separate invalidation. No universal zero-query, Android or performance acceptance follows.

## Provenance

[provenance.json](provenance.json) binds every copied receipt, both exact production diffs and the Android16 framework source URL/hash/anchors. Absolute paths inside verbatim receipts are original provenance, not relocated dependencies. The1.4MB framework source and owner test trees are not duplicated.

The [provisional original review](history/provisional-93-review.json.gz) is retained losslessly for history. It was superseded by the concrete finding651e and must not be used as clearance. The final40b5 review closes that finding only for the corrected source. Halley's original tree remains unchanged.

This archival step performs hash/JSON/gzip/link/committed-byte consistency checks only: no test, compiler, profiler, SQL, device or workload execution. The753 ordinary analysis remains pending root's actual terminal capture handoff.

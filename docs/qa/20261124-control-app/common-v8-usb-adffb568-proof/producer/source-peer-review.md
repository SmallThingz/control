# Batched observer lookup: independent source fidelity review

**SOURCE CLEAR** for the exact candidate below. No concrete compilation, matching,
freshness or workload-boundary defect found. This is not a build, Android runtime
or performance verdict; producer differential controls were still pending when
this source review was written.

Candidate ControlPhysicalPerfTest.java:
`3d46e187977a15039999dec942a086839ec2e47f38a74f42687a6a216ffd3524`,
47,194 bytes. Patch:
`8ca0fca9fd5a5f2c06156fb9d3a97381f6f6a1e5d5f7da1ee428ddf8a5304e03`,
6,226 bytes. Source folder:
`/workspace/control/.worktree/performance-campaign2-binding/.tmp/control-observer-batched-lookups-v1/`.

The retained baseline is byte-identical to the exact dd3080a Git blob,
`f2b48d1f107b6523aabfaad9096222c96394e732fe09141245fce9803837179a`.
The full diff has two localized hunks. Imports already provide List/ArrayList;
the new private classes introduce no Android API dependency.

## Findings

- home retains its short-circuit: the second resource and its ambiguity are
  checked only after the first query succeeds.
- emptySettings still queries ID, KEY and Apply eagerly, before the boolean
  predicate. Undo remains last and lazy. Missing Apply still fails readiness.
- selectedTheme retains per-query ambiguity and fresh second node creation for
  isSelected, including the null-node failure. The existing selected(String)
  and enabled(View) implementations remain unchanged.
- Each state predicate constructs a new local SemanticSnapshot. The first
  requested resource resolves before collection; later resource resolution and
  duplicate checks occur only when their query is reached. No snapshot survives
  an action, draw-state callback, poll or later predicate invocation.
- Snapshot capture prunes only detached/not-shown subtrees. A null node does not
  prune children. It adds no node-visible, global-rect, action-list or labelFor
  fallback. Actual EditText plus exact hint matches editor queries; noneditors
  require node-clickable OR View-clickable and exact text OR description.
- View identity and copied Strings are retained, never a recycled node.
  Acquired nodes recycle in finally even if copying throws. Errors propagate.
- The separately root-authorized standalone findIn type filter skips node
  creation only when EditText type makes that query impossible; traversal of its
  children remains. It does not prune based on View clickability.
- Reviewed call sites execute these predicates on main, through main(), await()
  or the main-handler draw-state callback. No asynchronous boundary is added.
- The whole workload, action and draw markers, reveal/ownership/admission,
  successful ACTION_CLICK/SET_TEXT checks, cycles, sleep cadence, snapshots,
  export/cleanup, and metric gates remain unchanged outside the localized hunks.

## Explicit equivalence boundary

Repeated node creation can execute accessibility-delegate side effects.
One captured semantic observation does not universally reproduce arbitrary
call-count-dependent, reentrant or concurrently mutated providers. The intended
contract is a read-only predicate within one main-thread turn. The sidecar's
B01/B02 limitations remain explicit; stable-fixture tests cannot erase them.

Fresh enabled/selected node reads are intentionally retained. A work-reduction
test must count one snapshot traversal PLUS those fresh reads, rather than
requiring one node creation total per View. The original action-time enabled
and ownership checks must not consume captured state.

Independent test-design artifact reviewed:
`/workspace/control/.tmp/control-observer-batch-query-equivalence/design.json`,
SHA256 `1331c291705d230b6bd00181bb69a814ed3d9095d58a1a0ce309c1aaa3c9d8c5`.
No duplicate test implementation or suite run was performed by this reviewer.

## Qualification boundary

This changes the observer's measurement overhead, not product app behavior.
The original untraced absolute failures, old unsupported-profile report, CPU
capture losses and policy-change failure remain retained. New observer artifact
identity proof, explicit driver/profile binding and fresh recordings are required
before interpreting its behavior; neither the existing a78 proof nor current
fixed-a78 paired driver admits the changed observer automatically.

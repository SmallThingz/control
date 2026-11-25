# Independent source review: native753 V5

**CLEAR_EXACT_SOURCE_AND_RETAINED_HOST_CONTROLS_WITH_LIMITS.** No concrete blocker was found in the reviewed V5 source and retained host controls. This is source-review clearance, not target sampling capability, runtime or performance acceptance.

The [original review receipt](review.json) is preserved byte-for-byte: SHA256 `7bd4d72e17629c4848889e51ca70dd01e0e1e1e2fdb9977e217032c1ac829c4a`, 9540 bytes. It binds producer commit `e8ae5e3fa7e499a8432574c4087a93947308026c`, controller `f6f3d3b37f316c7bae92875a40026b2c139ee5f41ed1318e5e0ea4e52d3dc10b`, config `af4e5e0f7b2284305dbaabba6f30a4db4a4a691fbc9b0f65779406353ed77aca`, input script `9833510e99656e1cd5af4768438be495e35b76f8f086b1d0ad142124bb273cf1` and manifest `39c8241ac794967f9c1a146de7e4234d9ccbc6c281972a6f4d5f2d3a28dbfaff`.

The exact target is Control `7530138778fd37429fe5d9f00834b32426edfd2e`, NativeUI `7e4b0c382d255d4251e60c81306c35a2eeb1977d`, signed QA `d3e8eef41bdec5c3f07b9323b3bad8417de0d38e781acd29c575086f9deee52f` (34552153 bytes). Fresh device, boot, PID, birth and fit bindings remain the operator's responsibility; the producer template remains unbound.

The review checked19 manifest entries,20 committed payloads,3 exact diffs,17 unchanged functions and9 unchanged cleanup phase bodies. It read the retained28 registration/state/binding controls and9 active-phase controls, their pinned source, result counts and raw successful logs. Those37 controls were **not rerun**. The retained real query independently supports the parser's distinction between builtin `traced` and a separate `perfetto.traced_perf` producer joined to its actual `linux.perf` source row.

The controller binds the real producer ID/PID/UID, checks exact owned producer and capture-client lifetimes, records the active lazy-property value without writing it, and labels registration as pre-start evidence. The config scopes sampling by PID only. Known-terminal init-stop, restoration checks, exclusive fresh attempt directories and no automatic replay remain intact. All four input actions and structural guards retain their reviewed behavior.

Limits remain explicit: registration and a running producer do not prove target samples or stacks; point checks are not atomic; unfamiliar query formats hold. Original V4 failure,8104 NOT_IN_SCOPE skips/no target samples, no_flush/DISCARD concerns and all raw evidence remain unchanged. No outline candidate is admitted by this review.

This compact archive adds only the original receipt, this scope note and a hash manifest. No controller import, test execution, RD staging, device action, trace query, source modification or performance reanalysis occurred while packaging. The receipt's `git_writes:false` describes the original review; this subsequent documentation commit is recorded separately by Git. The ordinary753 capture packet remains prepared; this archive makes no execution or selection claim for it.

Producer files remain at `/dev/shm/control-plugin-discovery-docs-v1-preserved/.tmp/native-cpu-attribution-753-v5`, accessible through the preserved `/workspace/control/.worktree/plugin-discovery-docs-v1` alias. [Archive manifest](manifest.json) records these small archive bytes.

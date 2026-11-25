# Current recovery state

**The corrected helper reconciliation and combined seal/archive succeeded once. Do not rebuild or reseal.** [Producer checkpoint04](producer-recovery-checkpoint-04.json), SHA25643ee5dd76c6a9305dc5c497c336a6adc3b2d0409656aaddba0304a6a27cc6542, supersedes checkpoint02's unknown helper state. The original helper failed only its name allowlist after javac and D8 succeeded. Separate audit/package reconciliation exited0 at chunk8490 using the existing DEX; combined seal/archive exited0 at chunk8510. Root read and verified this producer checkpoint, but has not independently retrieved the remote seal/helper receipt or artifact bytes.

Cloud export remains incomplete: only APK parts0–5 of31 (3MiB raw) are retained, no complete APK is assembled, and no helper JAR hash/export is available. Resume with read-only export of the existing `artifact-handoff.json`, `helper/helper-package-receipt.json` and `helper/audit-reconciliation-terminal.json` under the checkpoint's exact T path, then the existing helper and missing APK parts6–30. Verify whole-file hashes before binding the reviewed operator. Preserve partial files and original failures.

The final root control-plane read returned HTTP404 `tunnel_client_not_seen`, reporting no tunnel-client heartbeat for300seconds; DC reads returned -32603. No working route is established. [Routing addendum](root-routing-and-transport-addendum.json) corrects a separate coordination error: live root is6b053efa, not the historical Planck ID. The original checkpoint's incorrect routing field remains unchanged as evidence. No service restart, process inspection, build/package replay or device action followed this failure.

The [complete operator](../20261125-outline-cm-operator-prep/README.md) is source-clear; actual sealed artifact retrieval, binding-only review and fresh CM admission remain required. These are retrieval/runtime prerequisites, not another permission request. Production readiness is unaccepted.

---

The following checkpoint02 description is retained history, superseded where stated above.

# Corrected outline fixture: connection checkpoint

Producer checkpoint02 records successful Gradle compilation, signing and a reconciled APK audit for test-only libraryc338/Control40d39e7. The signed self-target fixture is **f39eeed0e47a0e2be6bcfc201547ab8616c4cff3b1e3cffde53a9264ff63de46**,16,144,993 bytes, with the existing8f5 signer, custom floating runner and private Activity. The producer verified782 production source files and2,005 compiled runtime classes equal to actual40b5. All five mounted methods remain **compiled, not run**.

The original e8 manifest-parser failure and c338 full-dexdump Unicode decoding failure remain preserved. Gradle itself succeeded; a separate audit reconciled the existing c338 artifact without rebuilding. This archive copies the producer's existing checkpoint byte-for-byte. Root read it and checked this copy; root has **not independently retrieved or rehashed the remote APK/audit receipt** during the outage.

RD/DC requests failed after the APK audit. Helper session281474976711587 was dispatched once and has **unknown terminal state**. No helper hash, combined seal or cloud artifact transfer is established. Zero APK bytes were transferred. No Android test execution, production deployment or readiness acceptance follows from this partial build evidence.

Resume by reconciling the existing helper session and exact durable terminal, then verify/package the existing helper, run the prepared combined seal once, and transfer the existing artifacts for operator review. Do not repeat Gradle/helper dispatch because a connection request failed. Lease expiry is not process completion. Root's separate USB full100 had already completed/restored/returned before the outage; this builder lane performed no device actions.

[Exact producer checkpoint](producer-checkpoint.json) retains source commits, original failures, tool sessions/chunks, remote paths, pending reads and the continuation sequence. The [manifest](manifest.json) verifies only this small documentation archive. No remote call, build, test, process query or artifact reconstruction was performed to create it.

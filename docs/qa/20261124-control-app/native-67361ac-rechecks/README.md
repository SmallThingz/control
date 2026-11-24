# Native host initial failure and subsequent rechecks

Read-only review of retained RD logs confirms **198 passed / 1 failed** on the
initial full run, followed by an isolated passing recheck and a separate full
**199 passed / 0 failed** rerun. **The original failure remains unclassified and
is not declared resolved.** This packet is bounded to source
`67361ac238073f0810562f89a7963f65b5189846` and its recorded host-only fixture
adaptation; it is not final acceptance of the later `626cd0c` test revision,
an Android artifact or a device/runtime/performance result.

[review.json](review.json) is a derived public review of the actual RD result,
provenance and log files. It retains exact command argv, timestamps, hashes,
sizes, aggregate counts and relevant failure excerpts. Original logs remain on
RD; they were read and hashed without executing tests or modifying that host.

| Run, 2026-11-24 UTC | Result | Scope |
| --- | --- | --- |
| 17:08:59.461895–17:11:21.667101 | exit **101**, **198 passed / 1 failed** | All targets; no failures suppressed |
| 17:11:52.918242–17:11:58.232252 | exit **0**, **1 passed / 165 filtered** | Exact memory-concurrency test only |
| 17:11:58.232714–17:12:46.026127 | exit **0**, **199 passed / 0 failed** | All targets; **0 ignored / 0 filtered** |

The full command is `setpriv --ambient-caps=-all cargo test --locked --offline
--release --manifest-path native/bridge/Cargo.toml --all-targets --no-fail-fast`.
Both full runs use that same recorded command. Counts were recomputed from all
eight `test result:` lines in each raw log; all hashes match the result receipts.
The isolated run's 165 filtered tests are explicit and are not represented as a
full-suite pass. The separately recorded format check passes; doc tests return
exit 0 with **zero tests**. Recorded `RUSTFLAGS`, `CARGO_BUILD_JOBS` and
`RUST_TEST_THREADS` are null. This review added no caps, timeouts or execution.

The initial failing test is
`memory::tests::concurrent_writers_keep_distinct_notes_and_remove_temporary_files`.
Its log preserves four worker assertions at `src/memory/tests.rs:369:17`:
`assertion failed: remember(directory, &key, "v", NOW).ok`, then the parent
scoped-thread panic. The assertion discarded the result message, so this record
cannot distinguish bounded contention from another write failure. Passing
rechecks do not establish the earlier cause or erase that failed run.

The later **test-only** commit
`626cd0ca685553fd45e46ca76723d54c4a4600f5` collects all eight results and elapsed
times before assertions. Source review shows it accepts success or the exact
pre-write busy response, verifies successful and absent busy keys before retry,
retries each definitive busy key once serially, then checks exact final values,
timestamps and temporary-file cleanup. This is additional diagnostic coverage,
not a proven diagnosis of the old failure. Its complete final execution evidence
is outside this packet; no result for that revision is inferred here.

## Source and retained RD paths

All originals are below:

`/mnt/downloads/dev/ai/control/.worktree/rust-host-67361ac/.tmp/host-qa/`

- `final/results.json`: **2,879 bytes**,
  SHA-256 `7336941d162ae92a80ea41198fe22dea0afa6bd9241ea90fd8c7286d0454d36f`.
- `final/logs/all-targets.log`: **21,932 bytes**,
  SHA-256 `203cb976c061a696f6ef213bdcb539676630c3a2b4d1ce63dea1a47565f20145`.
- `final-recheck/results.json`: **1,120 bytes**,
  SHA-256 `c318317e8aa07cf27c4219bbfbf110753fb8044f6e5acbb90a958d41213b59a8`.
- `final-recheck/memory-concurrency.log`: **426 bytes**,
  SHA-256 `561080697554ae3cbd26d31ce0246f9f838c2d9f2ed03d1ceb8ff0e920c22cbd`.
- `final-recheck/all-targets.log`: **20,780 bytes**,
  SHA-256 `18214dd21898244e8ec63a873f341ae30dc2d30d8ea23e04df9f21de1bd523ad`.

The review fingerprints all ten consulted result/provenance/log files, including
`final/provenance.json` and the owner summary. The latter's qualification wording
is not treated as evidence that the initial failure was resolved.

The retained provenance records production source tree
`e3ebeb52d50282470167da785cd2fb6f7d5ff532`. Its only tracked host-worktree
modification is `native/bridge/tests/phone_run.rs`, adapting hardcoded `/tmp`
expectations to the canonical environment-selected temporary directory. That
file's observed hash matches the recorded adapted hash
`8e1a13c9609ddec4f5b734203fa0bfce88cb971d734f154054d558e8ef7ece15`;
the recorded patch hash is
`4c5746a8c94463bf0ba3d2d7dcb91d66a74fcccc5d2e31f8d0f714db03c39ecf`.
Read-only HEAD/status checks reproduce that source identity and sole tracked
modification at archive time. Those checks are not continuous source attestation.

[manifest.json](manifest.json) hashes the derived review and authored narrative.
No native binaries or raw test payloads are copied into Git, and this packet does
not replace the original failed evidence with the later passing rerun.

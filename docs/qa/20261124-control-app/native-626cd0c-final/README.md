# Completed native host qualification at 626cd0c

The actual retained RD run at
**`626cd0ca685553fd45e46ca76723d54c4a4600f5`** passes **199 tests**, with
**zero failures, ignored, measured or filtered tests**. Format checking passes;
doc checking passes with **zero doc cases**. Archive review independently
reproduces the totals from all eight summary lines and **199 unique individual
passing test lines**, and verifies every result/log hash.

This later run does **not** classify or resolve the
[original 67361ac failure](../native-67361ac-rechecks/README.md). That initial
198/1 result and its unknown cause remain preserved. The revised memory fixture
retains diagnostics that the earlier assertion discarded; a later pass cannot
recover the earlier missing error message.

## Exact run and source boundary

[results.json](results.json) preserves three completed commands, all exit **0**:

| Check, 2026-11-24 UTC | Start–finish | Recorded result |
| --- | --- | --- |
| Format | 17:24:39.012839–17:24:45.344827 | pass; empty format log |
| All targets | 17:24:45.345172–17:27:41.028127 | 199/0/0/0/0 |
| Doc | 17:27:41.047859–17:27:55.878983 | pass; zero cases |

The full-suite argv is `setpriv --ambient-caps=-all cargo test --locked --offline
--release --manifest-path native/bridge/Cargo.toml --all-targets --no-fail-fast
-- --show-output`. The retained output includes successful-test diagnostics.
No test filter or skip is present in that command. Recorded `RUSTFLAGS`,
`CARGO_BUILD_JOBS` and `RUST_TEST_THREADS` are null. This archive performed no
test/build execution, introduced no cap or timeout, and changed no process.

[provenance.json](provenance.json) records source/toolchain/environment and the
completed finish time. The only committed native difference from `67361ac` is
**`native/bridge/src/memory/tests.rs`**, included through `#[cfg(test)] mod tests`.
The app trees at both commits are identical:
`f14426748635046e665972926fc5ab7a7a23fe6b`.
Those relationships were independently checked against Git. They do not by
themselves establish compiled Android payload or signed-APK equivalence.

The RD host worktree additionally retains the previously disclosed test-only
`phone_run.rs` adaptation from hardcoded `/tmp` expectations to the canonical
environment-selected temporary directory. [fixture-provenance.json](fixture-provenance.json)
contains its exact diff and hashes. Read-only HEAD/status/hash checks at capture
found that adaptation to be the sole tracked worktree modification, matching
the recorded post-adaptation hash. No production-source change is attributed to
that host fixture adjustment.

## Observed memory and boundary coverage

The raw all-targets log retains one `Concurrent memory fixture outcomes` line:
**all eight synthetic writers (`k0`–`k7`) returned `ok: true`**. There were
**zero busy results and zero serial retries**. All eight results match the
owner summary. This run therefore does **not** exercise the fixture's busy-key
retry branch. Diagnostic per-writer durations are test observations, not app
performance measurements.

All five boundary regressions added between `7bab758` and `67361ac` appear as
individual passing tests in this run:

- `receipt_normalization_uses_actual_native_bytes_for_all_numeric_spellings`
- `java_limit_reports_expand_to_bounded_native_size_errors`
- `oversized_malformed_or_mismatched_reports_are_never_normalized`
- `java_boundary_receipts_keep_pairing_proofs_and_idempotent_delivery`
- `oversized_malformed_phone_receipt_remains_rejected_and_uncommitted`

The names were checked against the actual added `#[test]` / `#[tokio::test]`
functions and raw log. [verification.json](verification.json) binds these checks,
the unique passing-test-name fingerprint, counts, source comparison and limits.

## Exact retention

Original RD directory:
`/mnt/downloads/dev/ai/control/.worktree/rust-host-626cd0c/.tmp/host-qa`

The byte-exact [qualification-summary.json](qualification-summary.json),
[results.json](results.json), [provenance.json](provenance.json) and
[fixture-provenance.json](fixture-provenance.json) are retained here. The three
raw logs are stored losslessly as [all-targets.log.gz](logs/all-targets.log.gz),
[doc.log.gz](logs/doc.log.gz) and [fmt.log.gz](logs/fmt.log.gz).

| Original | Bytes | SHA-256 |
| --- | ---: | --- |
| `qualification-summary.json` | 5,629 | `d086fcceb4a927acba693887573709c5cf7d6b3855e6800a0809c932f2ad65d6` |
| `results.json` | 2,925 | `add46b0edb6d179554113169366c465d86fe73dadf34f94c190c447ec377117c` |
| `provenance.json` | 5,369 | `9205937acc38b8f5e5460dfc753d8055ff00b910987c641e5191e2b46aa5bc03` |
| `logs/all-targets.log` | 37,377 | `e8042d9cd00c5a50e8412ae6042ce2259bc65f1967b7871d4db017f07c7794c2` |

[transfer-snapshot.json](transfer-snapshot.json) fingerprints all seven original
files and records their read stability. A **71,680-byte** in-memory transfer tar,
SHA-256 `ecfe969bddd2ef6a728b203638493d1cc9036175c15786dc396a543e59a5ef5f`,
was retrieved through bounded RD output and verified locally without exposing
its payload to the model. The originals also remain in the private cloud
directory `/workspace/control/.tmp/control-native-626-evidence`.

[manifest.json](manifest.json) binds stored and decompressed original hashes.
Test-name references to receipt proofs are not proof values; the retained
diagnostics concern synthetic fixtures. No phone, live provider, production
memory, credential, APK, signing or performance evidence is inferred from this
host-only qualification.

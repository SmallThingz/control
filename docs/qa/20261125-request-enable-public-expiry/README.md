# Public request-enable expiry regressions

**13 relevant host tests passed: five new public-handler tests and eight existing
request-enable tests; zero failures, 165 unrelated tests filtered out.** Tested on
base `f68b46f9956b4c933b5ac88b0cc0aeb3827955fc`, with no production change. The only
existing-source edit registers a module inside `#[cfg(test)]`.

The [new tests](../../../native/bridge/src/state/tests/request_enable_public.rs)
send serialized `tools/call` requests through the real rmcp dispatcher and
`Phone::call_tool`, using an in-memory transport. The existing monotonic test
clock advances deterministically; the public MCP call is first after each expiry
boundary, without an intervening manual sweep or phone authentication. Synthetic
phone requests use the actual in-process phone handler. No socket or device is
opened, and no sleep or runtime cap is used.

- At the original 120-second deadline, pending approval becomes `expired` and
  claimed consent becomes `unknown`. First-call receipt and approval variants
  reject stale authority; late claim/completion cannot publish an enabled result.
- Same-key replay and a fresh key coalescing onto the same consent at second119
  do not renew its deadline. Historical submission replies remain recoverable;
  they do not represent current job status or enablement.
- Original receipt/cancel proofs work at second299 and fail at second300. A
  second key that remains valid cannot extend those proofs, revive the expired
  original key, or authorize/cancel/read a fresh replacement using old proofs.
  Submission envelopes exclude result/route/tool capabilities; owner history
  remains readable, and a replacement still requires a newly visible prompt.
- At the 45-second idle pairing boundary, first-call receipt and replay variants
  revoke proof/replay access without phone traffic. Pending/claimed outcomes
  remain distinct and late phone messages receive `GONE`.
- A positive control accepts the identical completion report immediately before
  the deadline through the same handler, ruling out a malformed-report false pass.

[RESULTS.json](RESULTS.json) records counts, source and executable hashes, methods
and limits. Each attempt retains its exact command results, source bindings and
losslessly compressed logs. Attempt01 failed compilation because the new helper
lacked `Arc`/`Mutex` imports; no tests ran. Its original test source and tracked
patch are preserved. Attempt02 corrected those imports and added the positive
completion and submission-shape controls; formatting and all13 selected tests
passed against unchanged source. No production defect was exposed.

The pinned toolchain is Rust `1.100.0 (0ef1bc386 2026-11-09)`; executable hashes
are retained. Cargo used `--locked --offline --release --target
x86_64-unknown-linux-gnu --no-default-features --lib request_enable_ -- --nocapture`
and an owned RAM copy of the earlier target/cache setup. Original cache/target
evidence remains untouched. `cargo fmt --check` also passed. No wider suite ran.

This closes the retained public-handler/expiry-after-reuse host coverage gap.
HTTP transport/handshake, actual Android consent/Binder behavior and deployed CM
acceptance remain separate. No issuer retry, network query or device operation
occurred. Raw attempts remain under
`/dev/shm/control-request-enable-public-expiry-20261125/.tmp/`; Git retains compact
receipts only. [SHA256SUMS](SHA256SUMS) binds every sibling payload, including this
README; the source-binding archives bind the final Rust files separately.

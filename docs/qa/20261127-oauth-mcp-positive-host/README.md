# Positive offline OAuth-to-MCP host test

The exact test `oauth_tests::cimd_consent_to_production_mcp_mode_offline` passed: **1 passed, 0 failed, 225 filtered**, reported in **0.01s**. This is actual **host-only, in-process** execution. [Exact stdout](positive-test.stdout), [stderr (empty)](positive-test.stderr), [command](positive-test-command.json), and [terminal](positive-test-terminal.json) are copied byte-for-byte from the retained run.

The test uses synthetic owner data and the existing fixed CIMD fixture. It performs consent and authorization-code exchange, then authenticates to the real `authenticated_mcp`, `StreamableHttpService`, `LocalSessionManager`, and `Phone` composition. It exercises the supported `2025-11-25` initialize/initialized lifecycle, actual tool discovery, and one read-only `mode {}` call returning a disconnected state. It creates no sockets, external-service connections, pairing routes or device session.

## Source and compilation

The base is `73f19a26a73021fbe82a989a889b555634d741b6`, native bridge tree `8128b2b4f1272be0889d2b7dfb08645af63e642e`. The isolated stage contains 49 source files; its sole source delta appends the positive test to `native/bridge/src/oauth_tests.rs`. [The source manifest](source-manifest.json) records original Git blobs and base/staged SHA-256 values. Its observed repository HEAD was `39c498d9c6eaabf235533e597a582f1f802de939`; the compiled stage was pinned to the stated base.

The integrated test patch SHA-256 is `0d4d3c82ad0bd2bff4b8c3ed84e9a4d476af56a32a0dc245ab084c53ea72fa52`. The test was integrated after the current QA signing and frozen source checks completed; it changes test code only. The signed APKs retain production source73 identity.

[The compile command](compile-command.json) used a fresh host target, `--locked --offline --lib --no-run`, one job and default features (`cli`, `default`). [The compile terminal](compile-terminal.json) records exit 0 and approximately 93.94 seconds. The original large build logs are not copied; their exact sizes, SHA-256 values and retained paths are in [the inventory](inventory.json).

## Preserved parser failure and reconciliation

After compilation succeeded, the original runner failed while parsing Cargo stdout: `-vv` emitted 285 prefixed dependency build-script lines alongside JSON. [The original failed terminal](original-runner-failed-terminal.json) is preserved unchanged. This was a wrapper parsing failure, not a Rust compilation or test failure.

Root reconciled the existing output: one successful `build-finished` event, one newly compiled test executable, and matching staged source hashes. Root then ran only the named positive test; the compiler and prior 47-test suite were not repeated. [The concise reconciliation](compile-reconciliation-summary.json) records the evidence and retained executable mapping. The full original reconciliation receipt is referenced by hash in the inventory.

The old executable path in the command is historical: root subsequently archived the derived target cache losslessly and retained identical executable bytes at the path recorded in the reconciliation. This package includes neither executable nor cache. No restoration or rerun was performed for this review.

## Limits

This result closes the earlier test gap where authenticated `/mcp` returned a fixture string instead of exercising the actual MCP service. It covers the real components composed in-process, not the socket-owning server entry point. It does **not** establish Android Settings/Apply/Start behavior, Cloudflare routing, a live CIMD fetch, a ChatGPT plugin connection, or device/pairing acceptance. No APK or production behavior change is included.

This evidence was prepared outside the integration checkout and integrated after QA assembly/signing completed. A separate later read-only snapshot found no Control QA activity; no task was closed. Current supported device admission is still required. Original descriptors bind this package to retained evidence; they do not imply a live endpoint or overall end-to-end acceptance.

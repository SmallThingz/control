# Historical host validation

This is an archival transcription of the former `validation.json` record, version 1.
Its recorded pass belongs to the former Python runner at the source revision below;
it is not a test input or evidence that the migrated runner has passed.
All original fields, hashes, commands, counts, measurements, exclusions, and
source-review notes are retained below. Historical paths and invocations name
removed files and are not current instructions. Use [README.md](README.md) to run
the Node validator. The validator never reads this history.

| Original record field | Historical value |
| --- | --- |
| `record_version` | 1 |
| `status` | passed |
| `source_bindings[0].path` | native/bridge/src/mcp_provider.rs |
| `source_bindings[0].git_blob` | dff5f78eeaa989cea12cb0f44fbac42244c3725c |
| `source_bindings[1].path` | native/bridge/src/tools/modules.rs |
| `source_bindings[1].git_blob` | d50742c0ece8069aeb3e3c1785751461d0315c11 |
| `source_bindings[2].path` | native/bridge/src/tools.rs |
| `source_bindings[2].git_blob` | 65465d58502e911227232da6532a5726bb9e1ab9 |
| `source_bindings[3].path` | app/src/main/java/dev/aicore/app/phone/mcp/AndroidMcpDescription.kt |
| `source_bindings[3].git_blob` | f05f35e1085a6ee56e7bf55ddb99469ea1d099af |
| `source_bindings[4].path` | app/src/main/java/dev/aicore/app/phone/PhoneAction.kt |
| `source_bindings[4].git_blob` | 650ba901a55771e39f73f84c9f0c68017d48a943 |
| `source_bindings[5].path` | app/src/main/java/dev/aicore/app/phone/mcp/AndroidMcpException.kt |
| `source_bindings[5].git_blob` | 7d465a2af8ec62e84b478679abbc923c28ff2569 |
| `source_bindings[6].path` | app/src/main/java/dev/aicore/app/phone/PhoneSession.kt |
| `source_bindings[6].git_blob` | 62f76a83023fdcb455c0ace3f023016aa6dad7bc |
| `fixtures.plugin-discovery-v1.json.sha256` | c8966a217189d57ebee9a125b3aa1d528ed651f8608c705a8c39489fdd86cc57 |
| `fixtures.description-v1.json.sha256` | 1c5eeaeb8a12e4d08970ab19faeee71c0517210c88abaea3ca4f2b0e58aba3ac |
| `fixtures.numeric-boundaries-v1.json.sha256` | aa32b0cc5c46f3668f0ad9d2a83bbd357636d53f7bff777bc1b5c152868415ee |
| `runner.path` | docs/android-mcp-fixtures/validate.py |
| `runner.sha256` | fa2fc1808da87f2d77b85609f87c1ad3344d12327f223885034762f6f93a598f |
| `runner.run_from` | repository/worktree root |
| `runner.verified_invocation[0]` | python3 |
| `runner.verified_invocation[1]` | docs/android-mcp-fixtures/validate.py |
| `runner.verified_invocation[2]` | --source-ref |
| `runner.verified_invocation[3]` | b92f82f761bf0555a9b7cb08c3a4f69f20652142 |
| `runner.verified_invocation[4]` | --output-dir |
| `runner.verified_invocation[5]` | .tmp/plugin-fixtures-b92f82f-verified |
| `runner.fresh_rerun[0]` | python3 |
| `runner.fresh_rerun[1]` | docs/android-mcp-fixtures/validate.py |
| `runner.fresh_rerun[2]` | --source-ref |
| `runner.fresh_rerun[3]` | b92f82f761bf0555a9b7cb08c3a4f69f20652142 |
| `runner.exact_generated_commands` | The run writes full compiler/validator argv arrays and environment overrides to <output-dir>/validation.json. |
| `rust_counts.invalid_mcp_get` | 15 |
| `rust_counts.invalid_provider_requests` | 7 |
| `rust_counts.invalid_results` | 18 |
| `rust_counts.legacy_description_compatibility` | 4 |
| `rust_counts.legacy_static_requests` | 5 |
| `rust_counts.numeric_receipt_boundaries` | 6 |
| `rust_counts.receipt_mcp_results` | 2 |
| `rust_counts.standalone_tools_results` | 3 |
| `rust_counts.valid_discovery` | 11 |
| `rust_counts.workflow_requests` | 5 |
| `kotlin_counts.routed_workflow_requests` | 4 |
| `kotlin_counts.numeric_report_budget` | 6 |
| `kotlin_counts.valid_plugin_requests` | 11 |
| `kotlin_counts.invalid_provider_requests` | 7 |
| `kotlin_counts.descriptions` | 16 |
| `numeric_boundary_results[0].accepted_result_utf8_bytes` | 16384 |
| `numeric_boundary_results[0].android_helper` | ok |
| `numeric_boundary_results[0].case` | native_at_exact_limit |
| `numeric_boundary_results[0].java_utf8_bytes` | 16383 |
| `numeric_boundary_results[0].native_disposition` | ok |
| `numeric_boundary_results[0].native_utf8_bytes` | 16384 |
| `numeric_boundary_results[1].accepted_result_utf8_bytes` | 69 |
| `numeric_boundary_results[1].android_helper` | ok |
| `numeric_boundary_results[1].case` | java_at_limit_native_over |
| `numeric_boundary_results[1].java_utf8_bytes` | 16384 |
| `numeric_boundary_results[1].native_disposition` | size_error |
| `numeric_boundary_results[1].native_utf8_bytes` | 16385 |
| `numeric_boundary_results[2].accepted_result_utf8_bytes` | 69 |
| `numeric_boundary_results[2].android_helper` | size_error |
| `numeric_boundary_results[2].case` | java_over_limit |
| `numeric_boundary_results[2].java_utf8_bytes` | 16385 |
| `numeric_boundary_results[2].native_disposition` | size_error |
| `numeric_boundary_results[2].native_utf8_bytes` | 16386 |
| `numeric_boundary_results[3].accepted_result_utf8_bytes` | null |
| `numeric_boundary_results[3].android_helper` | ok |
| `numeric_boundary_results[3].case` | oversized_wrong_mode |
| `numeric_boundary_results[3].java_utf8_bytes` | 16384 |
| `numeric_boundary_results[3].native_disposition` | reject |
| `numeric_boundary_results[3].native_utf8_bytes` | 16385 |
| `numeric_boundary_results[4].accepted_result_utf8_bytes` | null |
| `numeric_boundary_results[4].android_helper` | ok |
| `numeric_boundary_results[4].case` | oversized_forbidden_nested_marker |
| `numeric_boundary_results[4].java_utf8_bytes` | 16384 |
| `numeric_boundary_results[4].native_disposition` | reject |
| `numeric_boundary_results[4].native_utf8_bytes` | 16385 |
| `numeric_boundary_results[5].accepted_result_utf8_bytes` | null |
| `numeric_boundary_results[5].android_helper` | ok |
| `numeric_boundary_results[5].case` | oversized_invalid_label |
| `numeric_boundary_results[5].java_utf8_bytes` | 16384 |
| `numeric_boundary_results[5].native_disposition` | reject |
| `numeric_boundary_results[5].native_utf8_bytes` | 16385 |
| `count_unit` | fixture evaluations, not distinct unit tests or assertions |
| `excluded_groups.stable_partition_cases` | 7 |
| `excluded_groups.stateful_implementation_scenarios` | 8 |
| `scope` | Host production-source parsing, raw result validity, direct receipt normalization, description normalization and direct report-envelope budget checks only. No Android runtime, transport, Hub delivery/storage, UI, receipt authorization, replay, post-call admission, revocation-race or external schema-refresh claim. |
| `source_review[0].path` | app/src/main/java/dev/aicore/app/phone/mcp/AndroidMcpClient.kt |
| `source_review[0].git_blob` | c89de09ea1a25210b9d4ec7f7a9f3df17a44df6e |
| `source_review[0].reviewed_behavior` | Remote classification stops after 32 matching active or inactive rows, never marks unqueried providers inactive, then filters selected identities against a fresh worker-side snapshot without refilling. Final publication checks remain local. |
| `source_review[0].reviewed_behavior_executed_by_fixture_runner` | false |
| `source_review[0].source_ref` | b92f82f761bf0555a9b7cb08c3a4f69f20652142 |
| `source_review[1].path` | app/src/main/java/dev/aicore/app/phone/PhoneSession.kt |
| `source_review[1].git_blob` | 62f76a83023fdcb455c0ace3f023016aa6dad7bc |
| `source_review[1].reviewed_behavior` | Check the full metadata envelope before tool loading and again after each nested tools result; fail on aggregate overflow without fetching later tools or publishing partial success. |
| `source_review[1].reviewed_behavior_executed_by_fixture_runner` | false |
| `source_review[1].source_ref` | b92f82f761bf0555a9b7cb08c3a4f69f20652142 |
| `source_review[2].path` | app/src/main/java/dev/aicore/app/phone/mcp/AndroidMcpProtocol.kt |
| `source_review[2].git_blob` | 3a544f550acfec829d480a0d35d26c2e7b51caca |
| `source_review[2].reviewed_behavior` | Reject an empty nextCursor in provider tools/list results; omission remains the end-of-pagination representation. |
| `source_review[2].reviewed_behavior_executed_by_fixture_runner` | false |
| `source_review[2].source_ref` | b92f82f761bf0555a9b7cb08c3a4f69f20652142 |
| `source_review[3].path` | native/bridge/src/tools/modules.rs |
| `source_review[3].git_blob` | d50742c0ece8069aeb3e3c1785751461d0315c11 |
| `source_review[3].reviewed_behavior` | discover_tool omits the unconditional receipt_continuation property default so schema default-prefill preserves legacy no-mode calls. The constructor is excluded from the host fixture driver. |
| `source_review[3].reviewed_behavior_executed_by_fixture_runner` | false |
| `source_review[3].source_ref` | b92f82f761bf0555a9b7cb08c3a4f69f20652142 |
| `source_review[4].path` | native/bridge/src/state.rs |
| `source_review[4].source_ref` | b92f82f761bf0555a9b7cb08c3a4f69f20652142 |
| `source_review[4].git_blob` | a025c426ff1544bf3d65dbc1560897b515ff4d1c |
| `source_review[4].reviewed_behavior` | For completed provider reports, normalize after request matching and before stored-result byte charging, validity checks and identical-delivery comparison. Transport, pairing, job state and receipt-proof integration remain outside this fixture runner. |
| `source_review[4].reviewed_behavior_executed_by_fixture_runner` | false |
| `source_review[5].path` | app/src/main/java/dev/aicore/app/phone/mcp/AndroidMcpClient.kt |
| `source_review[5].source_ref` | a758641ebf5b6fbd88d5f0d5a0e8a3d5a04691ff |
| `source_review[5].git_blob` | a04378cbbdf7c86904e02244131a70e2d53277d9 |
| `source_review[5].reviewed_behavior` | After tools/call returns, a final installation/admission failure is outcome unknown; read-only and pre-dispatch failures keep their classifications and no operation is replayed. Source review only; root owns application tests. |
| `source_review[5].reviewed_behavior_executed_by_fixture_runner` | false |
| `validated_source_ref` | b92f82f761bf0555a9b7cb08c3a4f69f20652142 |

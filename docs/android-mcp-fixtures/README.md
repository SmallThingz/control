# Plugin discovery fixture validation

Run the checked-in JSON fixtures against the real Rust and Kotlin parsing,
validation, and normalization functions from a selected Git revision:

```sh
python3 docs/android-mcp-fixtures/validate.py --source-ref b92f82f761bf0555a9b7cb08c3a4f69f20652142
```

Run from this repository or a worktree. Pass the full immutable revision above
to reproduce the latest recorded validation. This is also the runner's default;
it does not automatically follow current main. The numeric cases require the
receipt normalizer introduced by this fix. Fixtures are read from the directory
containing the script. Select later code explicitly.
No app or native source files are modified. The runner does not invoke Gradle or
build the bridge/application. It compiles two small host drivers with cached
dependencies and uses Cargo's `--offline` mode.

The script creates a unique owned directory under the worktree's `.tmp`, directs
compiler temporary files and Cargo output there, and prints its location. Its
`validation.json` records the exact compiler/validator argument arrays, fixture
SHA-256 hashes, source Git blobs, per-group counts, and pass/fail status. Successful
runs retain the driver binary/classes and source bindings but remove disposable
Rust build output. `--output-dir .tmp/<new-directory>` selects a specific new
directory; an existing directory is never overwritten.

To save source bindings and exact commands without compiling or claiming a pass:

```sh
python3 docs/android-mcp-fixtures/validate.py --source-ref b92f82f761bf0555a9b7cb08c3a4f69f20652142 --prepare-only
```

## Prerequisites

Use Python 3.9 or later, Git with the selected revision available locally, Rust
with edition 2024 support, and Java suitable for the cached Kotlin compiler. The
recorded run used Rust 1.100.0. Host compilation requires at least 64 MiB free;
`--prepare-only` needs only the small generated sources and command record.

Cargo must already cache `serde 1.0.229` with derive support, `serde_json 1.0.154`,
and their transitive dependencies. The Gradle module cache must already contain:

- Kotlin compiler-embeddable, stdlib, script-runtime, and daemon-embeddable 2.4.21.
- Kotlin reflect 1.6.10 and kotlinx-coroutines-core-jvm 1.9.0.
- JetBrains annotations 23.0.0 and org.json 20250517.

The runner locates Cargo on `PATH` or under `~/.cargo/bin`, Java on `PATH`, and
JARs under `$GRADLE_USER_HOME/caches/modules-2/files-2.1` or
`~/.gradle/caches/modules-2/files-2.1`. Override these with `--cargo`, `--java`, and
`--gradle-cache`. Missing dependencies fail locally; the script installs nothing.

## Source bindings and coverage

No parser, result validator, or normalizer implementation is checked into this
fixture directory. The runner reads implementation source with `git show`:

| Production source | Binding |
| --- | --- |
| `native/bridge/src/mcp_provider.rs` | Whole module; call `ProviderRequest::valid`, `ProviderResult::valid`, and `ProviderResult::normalize_for_receipt` on deserialized fixture values |
| `native/bridge/src/tools/modules.rs` | Call unchanged `plugins`, `discover`, and `route` functions; omit only the two MCP `Tool` constructors and their unused type imports |
| `native/bridge/src/tools.rs` | Bind unchanged `object`, `proof_schema`, `queued`, `flag`, `string`, and `MODES` declarations used by those functions |
| `app/src/main/java/dev/aicore/app/phone/mcp/AndroidMcpDescription.kt` | Whole file; call `normalizeAndroidMcpDescription` |
| `app/src/main/java/dev/aicore/app/phone/PhoneAction.kt` | Bind the unchanged `PhoneMcpProviderRequest` interface and call `parse`, supplying only its package/import context |
| `app/src/main/java/dev/aicore/app/phone/PhoneSession.kt` | Bind the unchanged `phoneMcpProviderReport` function and call its exact serialized-envelope budget check |
| `app/src/main/java/dev/aicore/app/phone/mcp/AndroidMcpException.kt` | Whole exception class required by the report-budget helper |

These are the production functions called by the existing Rust module tests,
`AndroidMcpDescriptionTest`, and `PhoneMcpProviderRequestTest`. Those existing
tests have no JSON-fixture loader. The docs runner supplies fixture iteration and
assertions in the same crate/module visibility context; it adds no app/native
test files and does not replace the existing test suite. Extraction fails if the
expected source declaration layout changes; review the binding before adapting
it. Kotlin runs on the host JVM with org.json, not Android's runtime.

| Fixture evaluations | Count |
| --- | ---: |
| Rust valid discovery | 11 |
| Rust invalid `mcp_get` | 15 |
| Rust legacy static requests | 5 |
| Rust invalid queued provider requests | 7 |
| Rust invalid results | 18 |
| Rust legacy optional-description compatibility | 4 |
| Rust standalone tools result markers | 3 |
| Rust workflow requests | 5 |
| Rust completed receipt `mcp_result` values | 2 |
| Rust numeric receipt normalization boundaries | 6 |
| **Rust total** | **76** |
| Kotlin description vectors | 16 |
| Kotlin valid plugin requests | 11 |
| Kotlin invalid provider requests | 7 |
| Kotlin routed workflow requests | 4 |
| Kotlin numeric report-budget boundaries | 6 |
| **Kotlin total** | **44** |

[`numeric-boundaries-v1.json`](numeric-boundaries-v1.json) describes the six
boundary cases without storing repeated 16 KiB payloads. The JVM driver inserts
the specified Java `Double` into a tool schema and pads the tool description
with ASCII `x` based on the actual serialized byte count. It calls the production
report-budget helper and writes that exact JSON for the Rust driver to parse.
Rust measures the deserialized result with its own serializer and calls the
production receipt normalizer; neither driver reimplements validation logic.

| Case | JVM envelope bytes | Native envelope bytes | Native disposition |
| --- | ---: | ---: | --- |
| Native exact limit | 16,383 | 16,384 | Success unchanged |
| JVM exact limit, native overflow | 16,384 | 16,385 | Bounded `provider_result_too_large` result |
| JVM overflow | 16,385 | 16,386 | Bounded size error; JVM helper already rejects this synthetic input |
| Oversized request-mode mismatch | 16,384 | 16,385 | Reject without converting |
| Oversized forbidden nested `resultType` | 16,384 | 16,385 | Reject without converting |
| Oversized 257-byte provider label | 16,384 | 16,385 | Reject without converting |

The last three inputs deliberately isolate native structural rejection; a
successful JVM byte-budget check alone does not make them valid Android output.
The bound stays exactly 16,384 bytes, inclusive, with no safety margin. Existing
`invalid_results` cases still check raw `ProviderResult::valid`; a valid-shaped
oversized success is invalid to retain unchanged even when normalization can
turn it into a bounded error. Per-case measured sizes and dispositions are saved
in the validation record.

These are fixture evaluations, not counts of distinct unit tests or assertions.
Some requests are intentionally checked by both implementations. The seven
`stable_partition_cases` and eight `stateful_implementation_scenarios` are
integration requirements, not executed by this host runner. Receipt checks cover
the contained `mcp_result` validation, not job ownership, proof expiry, or consent.
The runner also does not exercise transport, provider binding, UI approval,
installation changes, admission loss, route-revocation races, or external pinned
schema refresh.

In particular, this runner does not execute `queryRemoteAndroidMcpProviders`,
the worker's fresh installation snapshot, `phoneMcpPluginTools`'s incremental
payload checks, or `AndroidMcpProtocol.toolsResult`. The existing empty-cursor
fixture does execute the Rust result validator; it is not evidence of Android's
new producer-side cursor check. The source review in the record distinguishes
these changes from the source bindings actually used by the host drivers.
The runner calls the receipt normalizer directly; it does not execute `Hub`
delivery/storage, HTTP admission, receipt proofs, or replay handling.

## Recorded validation

[`validation.json`](validation.json) preserves the verified runner invocation,
counts, fixture hashes, and source bindings at
`b92f82f761bf0555a9b7cb08c3a4f69f20652142`. The original discovery and description
fixtures are unchanged; the numeric fixture and direct production-helper
bindings extend the earlier coverage. The record includes all selected source
blobs and the exact JVM/native byte measurements.

The checked-in runner completed both host drivers: 76 Rust and 44 Kotlin fixture
evaluations passed. This is a host
fixture-validation result, separate from root's application/JVM test suite and
device QA. It does not establish any of the runtime behaviors excluded above.

# Android MCP cross layer contract evidence

This handoff preserves the descriptions, active/inactive discovery and connection-request coverage review, including the final focused test outcomes supplied by Linnaeus on 2026-11-25. No additional production defect was established. Device qualification and deployment acceptance remain separate.

The lifecycle review is bound to `f8020d9cd541eb823afd7abee96fc5b11798d590` and its three commits `bdbdd8c`, `ebb54eb`, `f8020d9`. Linnaeus's test changes are a separate source set: they are **not part of that revision**. Their final patch and tested/formatted hashes are retained here without applying the patch. This documentation lane changed no production or test source and performed no test rerun, build, device action or RD operation.

## Deployment requirements

**The exposed external CM `mcp_get` pinned schema lacks `mode` and queue options.** The captured declaration permits only `name` and `show_tools`; it cannot express the new contract through its declared arguments. This was observed from tool metadata without a CM call. The external descriptor must expose `mode: active|inactive`, `request_key`, `receipt_continuation` and `cancel_continuation`, with the existing type and combination restrictions. Queue-only options must remain absent from legacy no-mode calls; do not add an unconditional `receipt_continuation` default. `name` plus `mode`, and inactive discovery with `show_tools:true`, remain invalid. See the [captured declaration](cm-tool-metadata.json) and [deployment requirements](external-deployment-requirements.json).

**Deploy the Android client and native bridge/server together as a compatible pair.** The new bridge accepts omitted descriptions on legacy provider rows from older clients. An old strict bridge does not accept new description-bearing rows or `op:"plugins"`. Repository `plugins/rc/.mcp.json` contains connection metadata, not the external pinned schema. Updating app/bridge source or that connection manifest does not establish an external schema refresh. The live endpoint identity and surfaced CM schema still require verification after an authorized rollout.

Request connection through `mcp(source:"apps", tool:"request_enable", arguments:{provider})`. `request_connection` is a fixture workflow label, not a missing public tool alias. Visible Control approval and separate provider consent remain required. An enabled success identifies the same provider with `enabled:true`; obtain a current route through active discovery. Provider text is untrusted metadata, not approval or routing authority.

## Subsequent final-source execution

After this historical packet was captured, commit `4534da1` applied the final tests. A fresh locked, offline Cargo build and execution passed the same nine unique test functions against the formatted source. See [the later execution record](../20261125-rust-contract-tests/RESULTS.json). The earlier ENOSPC rebuild below remains an incomplete historical attempt; it is not the current host-test status. Android provider flows and external connector deployment remain separate.

## Actual test outcomes

| Evidence slice | Actual outcome | Source and qualification boundary |
| --- | --- | --- |
| Existing JSON fixture driver | 76 Rust and 44 Kotlin fixture evaluations passed in retained evidence | Bound to `b92f82f761bf0555a9b7cb08c3a4f69f20652142`; not rerun. Evaluations are not distinct test counts. The driver excludes the 15 scenarios mapped below. |
| Android state and route lifecycle | 13 JUnit tests passed | Ran before Binder integration. Exact tested inputs and [test log](lifecycle-route.junit.log.gz) are retained. No old Binder coverage transfers to the later Binder implementation. |
| Android Binder and post-call admission | 16 JUnit tests passed | Compiled the integrated MCP source, then ran the two focused suites; [test log](lifecycle-binder.junit.log.gz). Host tests do not establish actual Android Binder/Activity behavior. |
| Linnaeus request-enable selection | **8 host tests passed, 0 failed** | Seven new Rust tests plus the existing discovery/approval guard; [named results](linnaeus-request-enable.log.gz). Includes contention, reuse, suspension/resume, deadline, lease/proof expiry and malformed success receipts. |
| Linnaeus HTTP transport selection | **1 host test passed, 0 failed** | Existing HTTP suite with three added discovery roundtrips: active default, active tools and inactive owner-only receipt; [result](linnaeus-transport.log.gz). Twelve malformed vectors and three transport cases are not extra test functions. |
| Linnaeus final formatting | Passed; exact formatter equivalence recorded | Two Rust files exactly equal `rustfmt` output from the successfully tested inputs; Python transport source is unchanged. |
| Separate post-format rebuild | **Incomplete due to ENOSPC; no tests executed** | Preserve the failure independently of the nine passing tests. The compiler log is empty; the execution report records exhausted RAM storage and incomplete output. No successful post-format compiler exit or fresh final-source rebuild is claimed. |

Linnaeus's **nine unique host test functions** used a direct `rustc` harness and read-only cached dependencies, not Cargo all-targets or an Android build. [Execution report](linnaeus-execution.json.gz), [test results](linnaeus-test-results.json), [compile provenance](linnaeus-compile-provenance.json.gz), [formatter equivalence](linnaeus-format-equivalence.json.gz) and [final source binding](linnaeus-final-source-binding.json) retain the distinction. The final patch is [archived separately](linnaeus-final-tests.patch.gz); applying it or composing a next candidate does not inherit runtime acceptance.

## Tests and remaining gaps

The original mapping contains all seven stable partition cases and eight stateful scenarios, with 28 exact named test references. The table gives representative tests and the limits of their assertions. Full class names, source hashes and retained result references are in [the preserved coverage report](coverage-report.json.gz). The receipt-expiry row incorporates Linnaeus's final results.

| Fixture scenario | Named host tests or source evidence | Remaining gap |
| --- | --- | --- |
| Enabled and granted | `localOptInIsNotEnoughToExcludeAnInstalledProviderFromInactiveDiscovery`; `activeQueryCountsAuthorizedResultsRatherThanDeniedInstallations` | Authorization records are supplied to real helpers; actual PackageManager and provider access are not exercised. |
| Disabled with provider grant | `discoveryDoesNotEnableProvider`; `localOptInIsNotEnoughToExcludeAnInstalledProviderFromInactiveDiscovery` | No real client observation of an existing remote grant or zero binds. |
| Disabled without provider grant | The same registry/partition tests | No disabled-provider runtime discovery or bind-counter evidence. |
| Enabled but denied | `lostGrantRetiresAnEarlierActiveResultWithoutClearingTheLocalOptIn` | Real denied callback through the complete serialized plugin receipt is not one executed pipeline. |
| Enabled but unavailable | `failedProviderWorkRetiresOnlyTheRouteAndPreservesTheExactFailure`; `deathCancelsPendingRequestsAndRejectsLateCallbacks` | No complete runtime unavailable-to-inactive receipt flow. |
| Ineligible service | `providerRequiresADedicatedUidThatResolvesToItsPackage` | Full exported/enabled/own-UID/signature eligibility through PackageManager is not executed. |
| Uninstalled service | `removedProvidersAreNotReintroducedByAnOlderAuthorizedSnapshot`; `freshSnapshotDropsProviderRemovedDuringALaterProvidersAccessCheck` | Removal is represented by supplied snapshots, not actual package removal. |
| Route revoked during tools/list | `localRevocationAndReenableCannotReviveTheCapturedRoute`; `lostGrantRetiresAnEarlierActiveResultWithoutClearingTheLocalOptIn` | No complete real-provider PhoneSession-to-native-publication flow. |
| Route generation replaced | `disableInvalidatesQueuedWorkAndOldRouteAfterReenable`; `lateFailureCannotRetireAReplacementRouteOrBlockRegistryWork` | Real approval, renewed provider grant and subsequent remote call remain runtime scope. |
| Installation replaced | `replacementWhileLaterToolsAreBlockedCannotPublishTheOldIdentity`; `provider_changed_receipts_do_not_grant_a_replacement_route` | Actual installation replacement between PackageManager scans is not executed. |
| Control approval denied | `discovery_does_not_turn_request_enable_into_automatic_approval`; `connection_requests_still_require_visible_approval_and_preserve_denial` | Actual Activity decision to absence of local opt-in remains device QA. |
| Provider consent denied | Adjacent provider-error routing and selection-invalidation tests only | **Actual provider ConsentActivity denial to `request_enable/provider_denied`, inactive membership and no new route is not established by these tests.** |
| Disabled description read | `absentOrWhitespaceOnlyDescriptionIsEmpty`; `metadataAlwaysIncludesDescriptionWithoutInactiveCapabilities`; source reads `descriptionRes` through `getText` | **Actual localized resource loading and zero disabled-provider binds are not established by normalization or wire-shape tests.** |
| Admission withdrawn | `admissionWithdrawalWhileToolsAreBlockedDoesNotPublishOrScanPackages`; `successfulMutationThenLostFinalAdmissionHasUnknownOutcomeWithoutReplay` | Activity focus/generation and Binder-to-receipt integration remain outside host acceptance. |
| Receipt proof expired | Retained `continuation_proofs_expire_without_erasing_legacy_receipt` plus fresh `request_enable_deadline_rejects_expired_responses_and_late_completion` and `request_enable_lease_expiry_revokes_proofs_and_late_completion` | Generic expiry uses `show_controls`; fresh enable tests exercise authentication sweeping directly. They do not guard removal of expiry checks from public handlers. Reuse tests preserve stored deadlines but do not subsequently assert expiry after reuse. |

Description normalization has retained Unicode, whitespace, control/bidi and UTF-8 boundary coverage. Active/inactive row validators enforce exact fields and capability isolation. Those results do not close the explicit resource-loading, binding and consent gaps above. The three new HTTP cases exercise the host public server and receipts; they do not identify or qualify the current device endpoint or externally pinned CM descriptor.

## Durable evidence

[evidence.json](evidence.json) records the current summary, source boundaries, stored/payload hashes and original provenance locations. Gzip files retain their exact original payloads; `gzip -dc <file>` reads them without modifying evidence. All relative files linked here are committed under this new documentation path; RAM paths inside source receipts are provenance, not a requirement for reading this preserved packet.

The original `coverage-report.json.gz` and `linnaeus-tests-initial.json.gz` deliberately retain their earlier **UNRUN** status. That historical status is superseded by the final outcomes above, `evidence.json` and `linnaeus-execution.json.gz`; it was not silently rewritten. The initial formatting failure and separate incomplete post-format rebuild are also retained.

No APKs, libraries, dependency caches or large source archives were copied. No existing evidence was removed, and no broad host suite was repeated for this preservation task.

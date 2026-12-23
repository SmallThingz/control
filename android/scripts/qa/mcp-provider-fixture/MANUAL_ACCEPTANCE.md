# Provider feature acceptance retained after packet retirement

The frozen `feature_flow.py` packet and its command guide are retired. They
pinned one historical provider APK and two exact Python dependency hashes, and
were source/syntax reviewed only, never device-qualified. Porting that packet
would invent a new device workflow. There is no replacement device runner here.

The following are **outstanding manual semantic acceptance requirements**, not
passing results. They preserve the old packet's actual Control feature checks.
Use only a separately approved operator workflow against its reviewed candidate;
this document supplies expected behavior, not installation or device commands.
The README's broader device matrix also remains required. No host test below
establishes Binder, Android resources, visible consent, or end-to-end behavior.

## Evidence and scope

Bind observations to the reviewed main QA app and fixture artifacts, signer,
dedicated package identities, selected provider variant, and current pairing.
Changed installations/candidates invalidate an earlier run. Keep credentials,
sessions, routes, job identifiers, request keys and receipt proofs private; public
reports should identify cases and outcomes without those values. Preserve visible
prompt, task, focus and manual decision evidence separately from receipts.

Start each positive or decline case with all three fixture integrations disabled
locally and their old provider grants revoked. Keep unrelated integrations
inactive before tool discovery and avoid interleaved fixture calls. Keep the
provider process alive during consent because pending consent expires on
restart. A fresh positive run after a decline requires a deliberate manual reset
and separate evidence. Existing request and receipt expiry still apply.

## Retained acceptance cases

| Former phase / case | Required actual-app observation |
| --- | --- |
| Baseline: legacy discovery | Default `mcp_get` returns only the static `sources` envelope, in order `files`, `ui`, `requests`, `apps`, without tools. Expanded legacy discovery includes tool input schemas. Named `apps/call` requires `provider`, `route_ref`, `tool`. Live `tools/list` exposes one `mcp_get` schema with string mode enum `active`/`inactive`, boolean `show_tools` and `oneOf`. |
| Baseline: installed metadata | All three fixture providers are inactive, none active. Each label is `Control MCP QA fixture`; provider IDs identify the exact package/service. Plain description is `Read-only synthetic QA tools. Access requires this provider’s consent.` Missing description is empty. The unchanged long vector normalizes to `QA provider with Unicode bidi safe 多言語 😀 onetwo ` followed by exactly 227 `é` characters: 511 UTF-8 bytes, within 512. Verify Android's packaged resource decoding and Control's result, not a host normalizer. |
| Metadata shape and bounds | Result is `plugins`/`ok`, with exactly mode and providers in its value. At most 32 rows, unique IDs, string labels at most 256 UTF-8 bytes. Descriptions are trimmed, single-spaced, at most 512 UTF-8 bytes, with no remaining non-space whitespace, C0/C1 controls or bidi controls U+202A–U+202E/U+2066–U+2069. Metadata-only rows contain only id/label/description, plus a route for active rows; nested tools appear only when requested. |
| Request enable | One pending `apps/request_enable` receipt for the selected provider. Pending is not proof of visible UI or permission. Manually verify exactly one provider consent dialog, including the near-limit long disclosure. No additional Control approval dialog appears. Consent must inherit the qualified floating Control task, with the expected focus and readable controls. |
| Resume enable | Read that original job to `completed`; require `mcp_result` operation `request_enable`, status `ok`, and exactly the selected provider with `enabled:true`. The provider's manual approval and Control's identity/access recheck are required. |
| Active discovery | Exactly the selected fixture service is active. Read metadata before requesting nested tools and stop if an unrelated integration is active. The current route is 32 lowercase hex characters and remains stable between those two observations. |
| Tool listing | Exactly `fixture_status` and `fixture_echo`, inside the nested tools envelope. Both schemas are objects with `additionalProperties:false`; status has empty properties; echo requires only `text`, a string with `maxLength:128`. Both advertise `readOnlyHint:true`, `destructiveHint:false`. |
| Status call | One actual `apps/call` using the returned provider/current route. Require `call`/`ok`, `resultType:complete`, `isError:false`, exactly one text content item whose decoded value equals structuredContent. Variant matches; fixture is `control-qa`; generation is a nonnegative integer and tool_calls a positive integer. |
| Echo call | One actual call echoing exactly `QA 多言語 😀`. Check the same content/structuredContent agreement and variant; tool_calls increments exactly once from status. |
| Revocation | Turn the selected integration OFF in Control Settings. Verify that its provider-side durable watermark covers the disabled activation and its actual `getAccess` is no longer granted, including after a provider process restart. All three become inactive metadata-only with no active route. The old route must definitively fail with `provider_denied`, `provider_disabled` or `provider_changed`; no additional fixture tool invocation. A failed local route alone does not prove provider revocation. An unknown, unavailable, forbidden or unsupported result is not a successful remote revoke. |
| Finish | Close only this test's MCP session and retain private evidence. Closing a session is not app/task cleanup and does not itself revoke a provider grant. |

## Separate manual decline cases

Each decline case starts fresh, performs baseline and one enable request, then
reads that original receipt. It never lists provider tools, saves an active route,
submits a fixture tool call or uses an automatic approval API.

| Case | Manual decision and exact terminal result |
| --- | --- |
| Cancel before claim | Cancel the original pending job using its own cancellation authority before the provider continuation is claimed. Receipt has only id and `outcome:cancelled`; no `mcp_result`. No consent dialog or provider grant is created. |
| Provider decline | Deny the sole provider consent dialog. Receipt has only id, `outcome:completed` and `mcp_result` with exactly `op:request_enable`, `status:error`, `error:provider_denied`; no success value. |

After cancellation or provider decline all three fixture services remain inactive, with no active
fixture route and zero tool calls submitted by this case. Finish by closing the
case's session. Cancellation, expiration, unavailable, forbidden, failure,
unknown outcomes or successful enable do not substitute for the selected denial.
Receipts alone cannot prove which visible decision occurred.

## Receipt semantics retained

Explicit-mode discovery and apps operations return queued receipts. Pending
`queued`, `awaiting_provider_consent` and `claimed` outcomes require reading the original
receipt, not resubmitting. Coalesced provider consent is still pending. Preserve
the original submission identity before dispatch; a lost response, missing
session, expired proof or unknown outcome requires private reconciliation, never
automatic replay or a fresh-route retry. Cached completed evidence is not a new
observation. Provider results and decline receipts are bounded to 16 KiB.

Protocol placement remains top-level request key/continuation for `mcp_get` and
inside `mcp.arguments` for apps operations. These are acceptance details for a
separately reviewed workflow, not instructions to recreate the retired client.

## Coverage accounting

The fixture retains `CallerPolicyTest` and `FixtureProtocolTest` unchanged.
`GrantLedgerTest` additionally checks caller-scoped revision revocation and restart persistence. `CheckFixture.java` replaces every former Python static assertion:
manifest identity/flags/services/activities/permissions, raw description vectors
and byte-identical production AIDL. Node utility tests cover local signer report
parsing and text provenance only. None of these tests exercises the app endpoint.

Existing app tests remain in `app/src/test/java/dev/aicore/app/phone/`:
`PhoneIntegrationApprovalTest`, `PhoneSettingsIntegrationConsentTest` and
`PhoneMcpProviderDiscoveryTest`; the `mcp/` subdirectory retains
`AndroidMcpDescriptionTest`, `AndroidMcpPluginContractTest` and
`AndroidMcpRouteLifecycleTest`, among others. These cover component behavior such
as metadata normalization, consent state, discovery and route retirement; they
do not replace this manual end-to-end matrix. Those app tests require their own build-bound execution; static fixture checks
do not establish their results.

Retirement removes the executable phase driver, not these feature requirements.
Actual endpoint/UI acceptance remains **unverified** until separately observed.

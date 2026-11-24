# Final provider flow — root execution plan, source review only

Reviewed 2026-11-24 at `19f5704480499448bdf982d28c81045e5875b923`.
No phone interaction, credential read/issuance, auth change, build, RD process
query, cache deletion or runtime feature test occurred. Only this plan is written.
No applicable AGENTS.md was found at the workspace/repository or scoped ancestors.

## Bindings and prerequisites

| Input | Exact identity |
| --- | --- |
| Frozen production source | `67361ac238073f0810562f89a7963f65b5189846` |
| Installed QA, per handoff | `43960d5946cdb8fbf075b6f62ca3d0ebb3fa34d2e2a61f1dce95595416243628` |
| common-v8 observer, per handoff (not invoked here) | `bf76b282748ace5f28b88cd596ad5b751209fe932db77121308736d45a6561cb` |
| Required fixture APK | `8bbda04b1b4ac1e9616e6ddd11bb43eb6b4839a881abba88bc27374a69126cbc` |
| `scripts/qa/mcp-provider-fixture/feature_flow.py` | `edd45d8106a3e886ae98d2eb4b0ce8c5ba0ec612f7b161d395bf7bc3b53cceef` |
| `scripts/qa_recovery.py` | `8cd277547dbeb00ca0ee3eb7c9de4a3c44900c72b1736d2657b2c577819ba7e2` |
| `scripts/qa_recovery_mcp.py` | `4563b022aca5530b4dd76eb19d1117af11a081215f23ac81ed3848173f8887b8` |

Only the coordinator/root may later execute these steps. Recheck current floating
geometry, task ownership, focus, recording/IME conflicts and readable unobstructed
fit before input. Preserve the qualified 421-dp width and rotation-specific height;
do not rotate, resize after failed admission, substitute fullscreen or reuse an old
fit claim. The handoff's visible-interaction hold is not released by this review.
Never query, inspect or signal RD PID 21768; no broad RD process scans.

QA is `app.smallthingz.control.uiqa.cloud`; fixture is
`app.smallthingz.control.qa.mcpprovider`. Historical UIDs are 10709/10714, but the
helper resolves dedicated current UIDs, different from each other, and binds APK
hashes/first-install identities. Both packages must be unstopped. Use the existing
reviewed floating launch routes; keep the fixture process alive through consent.
No reinstall, app-data edit or process restart is a substitute for UI revocation.

## Normal QA Start (future root actions)

1. Verify the live Activity package is QA, not merely the visible name Control.
   Open **Settings**. If onboarding remains, use **Continue** to provider setup.
2. Under **Permissions**, verify **Notifications** is allowed for QA. If absent,
   root must resolve it through the normal QA Android permission UI; the row may
   open this package's notification settings after the one-time prompt. This
   review grants nothing. Leave accessibility, battery exemption and other grants
   unchanged; do not enable cross-app access for this synthetic provider flow.
3. Under **Provider**, select **Cloudflare**. Privately enter a genuinely fresh
   connector token from the deferred route below in **Cloudflare connector token**
   (`PhoneTunnelCredentialField.CLOUDFLARE_CONNECTOR`). Keep it masked; never select
   **Show connector token**. **Client token** is a different, read-only local MCP
   bearer field: do not Generate/Regenerate, paste a connector token there or seed
   controller files. Normal Start loads/creates the local controller itself.
4. Tap the checkmark action **Apply changes**; require return to Home. Invalid
   input stays in Settings with **Enter a valid Cloudflare connector token.**
   Validation is lexical, not proof that Cloudflare authorized the token.
5. Home: select **Android** only; leave Termux, Shizuku and root off. Tap **Start**
   once while QA is focused and unlocked. Wait for controller/target preparation;
   do not bypass disabled controls or start services directly.
6. Expect **Connecting…**, possibly **Connecting tunnel…**, then **Stop** and the
   session transcript. Connected tunnel status on this Home path is intentionally
   blank; do not require an invented persistent “Tunnel connected” banner.
   **Connection available.** in **Background connection** is local availability.
   Retrying/setup/foreground-only warnings do not qualify active recovery.
7. Require a sole IPv4 loopback 18766 listener owned by the resolved QA UID and
   authenticated MCP `mode`: `connected:true`, `allowed_modes` contains `android`,
   stable 32-hex `request_scope`, positive integer `request_time`. The feature
   helper checks these before work and guards each POST. It uses only
   `127.0.0.1:18766/mcp`; production 8765/8766 are not targets. Separately, any claim
   of Cloudflare edge readiness requires QA-owned `/ready` HTTP 200 and
   `readyConnections > 0`; this feature helper does not check that or establish
   recovery. No external ingress success is implied by local feature passes.

UI labels here are English source strings/semantic targets, not stable R.id
selectors. Resolve actual live nodes; do not fabricate package:id IDs. Start's
source path is `toggleSession → start(local=true) → ensureTunnelConfigured →
startConfigured → startPairing` in `PhoneActivity.kt`. Apply uses
`persistPhoneSettings` and `observeSettingsApply`; no instrumentation substitute.

## Common reset and exact metadata

Before EACH scenario, in QA **Settings → Integrations**, switch all three fixture
rows off if necessary and **Apply changes**. Their shared label is **Control MCP
QA fixture**; identify each by the full service ID shown in its detail. In the
qualified fixture dashboard press **plain: Revoke / allow new consent**,
**missing: Revoke / allow new consent**, and **long: Revoke / allow new consent**.
Each should show **Consent required**. This resets grants, not cumulative counters.
Use **Refresh counters** and record synthetic tool-call counts. Other integrations
must already be inactive; stop if any is active rather than modifying it. Return
to focused QA before submitting an enable request. Run one flow/client at a time.

Every scenario selects `--variant long`. Full selected provider ID:
`app.smallthingz.control.qa.mcpprovider/app.smallthingz.control.qa.mcpprovider.LongDescriptionProvider`.
The other suffixes are `PlainProvider` and `MissingDescriptionProvider` under the
same package/component prefix. Baseline checks all three, not just long:

| Variant | Exact normalized description | UTF-8 bytes |
| --- | --- | ---: |
| plain | `Read-only synthetic QA tools. Access requires Control approval and this provider’s consent.` | 93 |
| missing | empty string | 0 |
| long | literal `QA provider with Unicode bidi safe 多言語 😀 onetwo ` followed immediately by exactly 227 `é` characters | 511 |

Long has no trailing whitespace or `END`; its SHA-256 is
`bc47ff58f19c003a2eea8dee1d35328d9346a167e2a5e16f3b5e7c275f67061c`.
The 512-byte bound applies to description data, not the surrounding UI disclosure.
Settings and Control approval append **From this integration: {description}**;
missing omits that paragraph. Require readable/scrollable full long disclosure,
safe bidi/control handling and the exact service identity. A receipt alone cannot
prove visible disclosure or a manual button choice.

## Root phase invocation (not executed)

Stage the three hash-bound scripts through the existing approved route. Set
`QA_PYTHON`, `QA_FEATURE_SCRIPT`, `QA_RECOVERY_SCRIPTS_DIR` to actual reviewed
device paths, and `QA_RUN_DIR` to a fresh canonical absolute root-owned 0700
directory in the approved `.tmp` area (never `/tmp`). Dependencies must be in the
specified directory; scripts must be regular single-link root-owned files, not
group/other writable. The helper creates 0600 state/lock files. Do not print or
commit their contents: they contain session IDs, request keys, routes and proofs.

```sh
qa_feature() {
  "${QA_PYTHON:?}" "${QA_FEATURE_SCRIPT:?}" "$1" \
    --qa-scripts-dir "${QA_RECOVERY_SCRIPTS_DIR:?}" \
    --state "${QA_RUN_DIR:?}/${QA_SCENARIO:?}-long.json" \
    --expected-qa-sha256 43960d5946cdb8fbf075b6f62ca3d0ebb3fa34d2e2a61f1dce95595416243628 \
    --expected-script-sha256 edd45d8106a3e886ae98d2eb4b0ce8c5ba0ec612f7b161d395bf7bc3b53cceef \
    --variant long --scenario "$QA_SCENARIO"
}
```

Set `QA_SCENARIO` to the table's scenario, then invoke `qa_feature PHASE` one phase
at a time. Use a fresh journal for each scenario; do not reuse/edit a failed or
finished journal. Keep each journal for receipt reconciliation.

| Scenario | Ordered phases and manual boundary | Mandatory terminal checks |
| --- | --- | --- |
| `control-decline` | `baseline`, `request-enable`; on matching **Enable integration?**, inspect long disclosure then press **Reject**; `resume-denial`, `denied-inactive`, `finish` | Receipt has ONLY `id,outcome`, with `outcome:"denied"`, no `mcp_result`. No provider consent/grant. All three inactive, no active fixture route, `fixture_calls_submitted:0`, visible tool counters unchanged; long remains Consent required. |
| `provider-decline` | Fresh reset/journal; `baseline`, `request-enable`; Control **Accept**; on **Allow Control QA to use this fixture?**, verify QA package, pinned signer, **Service: long**, scopes `fixture_status`/`fixture_echo`, then press **Deny**; `resume-denial`, `denied-inactive`, `finish` | Receipt has ONLY `id,outcome,mcp_result`; `outcome:"completed"`, `mcp_result:{op:"request_enable",status:"error",error:"provider_denied"}`. All three inactive, no route/calls; long dashboard Denied, counters unchanged. |
| `positive` | Fresh reset/journal; `baseline`, `request-enable`; Control **Accept**, then verified provider consent **Allow these two tools**; `resume-enable`, `active`, `call-status`, `call-echo`; dashboard **long: Revoke / allow new consent**, return to QA; `revoked`, `finish` | Enable completed with request_enable/ok and exactly `{provider:<selected ID>,enabled:true}`. Only long active; stable 32-hex route, first no tools then exactly two nested read-only tool schemas. Both calls complete, `isError:false`, matching JSON text/structured content. Revoke makes all three inactive and old route definitively rejected. |

Control prompt body is **The connected agent requests access to Control MCP QA
fixture ({full selected ID}) and its tools. The provider may ask for permission
separately.** Provider consent must actually appear in the originating floating
Control task, with correct fit/focus; if it does not, stop and retain the failure.
Do not enable through Settings instead of exercising the queued approval, use
`respond_enable`, or use Back/cancellation as evidence of the selected decline.
The ordinary request lifetime is 120 seconds; approve promptly without changing it.

For `call-status`, require `fixture:"control-qa"`, `variant:"long"`, integer
`generation >= 0`, integer `tool_calls > 0`. For `call-echo`, require exact text
`QA 多言語 😀` and count exactly status-call count + 1. On dashboard revocation,
long becomes Consent required and generation advances. Do not disable/reset it
again before `revoked`: require inactive metadata/no active route, then the saved
old route's status call must return `status:"error"` with `provider_denied`,
`provider_disabled` or `provider_changed`. Refresh visible counters afterward;
the rejected stale call must not increment tool calls. The helper checks rejection,
but does not itself assert the post-revocation dashboard counter.

`queued`/`awaiting_approval`/`claimed` means pending: helper emits
`passed:false,status:"pending_repeat_same_phase"` even with exit 0. Reinvoke only
that SAME phase/journal to read the original job. `already_complete` is cached
evidence, not a fresh observation. Never replay a submission after unknown/lost
outcome, expired proof, missing session or identity/pairing change. Cancellation,
expiry, unavailable, forbidden and unknown are not denial/revocation passes.
Require all phase results plus `finish`: positive `flow_complete` can become true
at `revoked`, whereas negative requires `finish`. Finish closes only this client's
MCP session; root separately owns any normal Stop or targeted window cleanup.

## Genuine fresh Quick Tunnel route, deferred

Prior source `.tmp/provision-control-qa-quick-tunnel.py`, SHA-256
`72f4abcf2ec29553490e5e621daddd5225fa785be132a26bc1b688dde41954a8`, documents the
pinned cloudflared 2026.10.7 contract. It makes ONE TLS-verified empty-body
`POST https://api.trycloudflare.com/tunnel`, with `Content-Type: application/json`
and `User-Agent: cloudflared/2026.10.7`, no Authorization/cookies, redirects or
automatic retries. Only a valid successful provider response supplies the issued
account tag, secret and tunnel UUID; the helper encodes those as standard Base64
of JSON keys `a,s,t`, preserving the already-Base64 secret. No fabricated input or
existing credential is accepted. The app later launches `tunnel ... run` with that
token privately in `TUNNEL_TOKEN`.

Root's deferred invocation, immediately before normal QA Start, from the reviewed
checkout and using an EXISTING approved private directory under `.tmp`:

```sh
python3 -B .tmp/provision-control-qa-quick-tunnel.py \
  --provision --output-parent "$QA_PRIVATE_STAGING"
```

It prints only a receipt path and creates a fresh 0700 directory/0600 files.
`response.json` and `token.txt` are secret; never output/attach them. Success is
`issued_unverified`, not connection/recovery acceptance. Failure preserves the
attempt; no blind repeat on 429, rejection or unknown outcome. Retain original
failure/backoff evidence; a later deliberate attempt remains separate. Never reuse
production, artifact-transfer or protected email-auth tunnel credentials. This
review opened no saved response/token/issuance receipt and made no network request;
current issuance success and credential freshness are not established.

## Verification and unchanged acceptance boundary

The existing read-only `tests/check_fixture.py` passed manifest, description-vector
and exact AIDL checks. Six Python sources compiled in memory; both pinned recovery
dependency hashes match. Description bytes are 93/0/511. Initial review assertion
incorrectly expected plain=90 and FAILED with actual `{plain:93,missing:0,long:511}`;
the corrected in-memory check passed. This was a review-check error, not an app
failure. No provisioning tests that create temporary files or builders were run.

Current and frozen `app/src/main` Git trees both equal
`ab6eb04c3840dfb7b987c08c7d7d48f57165ba61`. Source anchors: `PhoneActivity.kt`
(Start/settings), `PhoneSettingsConnectionSections.kt` (fields),
`PhoneIntegrationApproval.kt` and `PhoneSession.respondToIntegration` (decisions),
`PhoneMcpProviderSettings.kt` (identity/description rows), fixture
`ConsentActivity.java`, `FixtureActivity.java`, `FixtureState.java`, `GrantLedger.java`,
and `feature_flow.py`/`FEATURE_FLOW.md`. The flow does not call process snapshots
or the generic queue replay/poll helper. This is source equivalence/static evidence,
not an independent APK reconstruction or a device pass.

All original failures in `docs/CONTROL_PRODUCTION_QUALIFICATION_20261124.md` remain:
v8's `primary_samples_equal=false`, the unclassified native failure and earlier
UI/collector failures are not resolved by this plan. Actual denial/approval/call/
revocation, physical IME, performance, recovery and production acceptance stay open.

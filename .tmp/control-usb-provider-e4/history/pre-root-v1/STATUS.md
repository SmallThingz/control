# USB provider preparation status

2026-11-24 — implementation in progress; no device action.

Owner: Planck. Independent reviewer: Averroes
`6b05d435-ada0-83ec-8768-d50ac28c109f`.

Existing host-plan commit: `9b9e6d76a165188a5b844c05b309ef9a0190695e`.
Next artifact: `run_provider_usb.py` plus focused mocked tests, confined here.
Source engine remains `scripts/qa/mcp-provider-fixture/feature_flow.py`, SHA
`edd45d8106a3e886ae98d2eb4b0ce8c5ba0ec612f7b161d395bf7bc3b53cceef`.

Exact target e4/f233/e17, USB MZONCYTO5DW8Y9S8, QA UID11519,
1000x1600/421dpi/rotation0/display0. Shell UID2000 verified by root; Android root
remains unverified, not prohibited. Root alone operates the phone, after performance.

Planned adapter keeps the original phase/queue/denial/stale-route checks; uses
host-owned private state and a module-local ADB HTTP transport. APK hashes must
come from device sha256sum, never host opens of Android paths. Every connection,
including session DELETE, requires real device kernel listener UID evidence.
No inferred UID from package/auth success and no host HTTP fallback.

Actual kernel UID query capability, fresh provider issuance, normal Settings
Apply/Start, saved local Client token availability and its approved private
phone-to-host transfer are pending. Normal Home Start has no credential-free
local-only route. Copy client token populates sensitive phone clipboard only;
it does not establish a host handoff. No credentials/runtime IDs are fabricated.

No new driver/test result is frozen yet. Earlier plan-only validation and its
retained path-assumption failure remain historical.

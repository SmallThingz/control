# USB active recovery: selected route and remaining gates

Source review only, 2026-11-24. **Use the existing Android-root recovery and
provider backend, preserving every check.** The coordinator reports a single
`/vendor/xbin/su -c /system/bin/id` returned exit 0, empty stderr, UID/GID/groups
0 and `u:r:magisk:s0`; all eight post-comparisons passed in
`B/root-capability-01/root-reconciliation.json`. This is a coordinator receipt
reference, not an independently archived runtime result here. Shell UID2000 was
already verified; root was previously unverified, never prohibited. UID0 alone
does not prove the interpreter, private-data or kernel-metadata checks work.

Exact app remains e4c20fbc9f47c9e24ac130fb42bb85cf97798ed9 / library
e17bec64e38a2d4f1758f993dc1199a57b321a1a, signed QA
f23305fa1652303d7d1855ffece459188a9dafc9c168459f54f138badf023c4e,
34,564,441 bytes, expected USB user-0 UID11519. Reobserve identities at admission.
Root alone operates the phone. No new test, build, device action or process
operation occurred in this review. Physical IME/performance results are separate;
active recovery and production acceptance remain open.

## Ownership and source binding

Heisenberg owns this review in `physical-ime-attempt2-evidence`; root owns the
current qualification/handoff documents. Planck implements only the provider
launcher at `.worktree/performance-campaign2-binding/.tmp/control-usb-provider-e4/run_provider_root.py`;
Averroes independently reviews it. The subsequent final handoff is commit
`7ba55489ac2fff73eac47587e09d0f607d32bf24`, launcher SHA256
`8581a8f9f395f2a297870872f89bf7135240853d87f5bf42c2603585ae016b8a`.
This reviewer verified those local launcher bytes and review SHA256
`c404bd87950686c43b10faf938d6938b10035bd7e6e55f2ba18d9de352605ebc`:
**CLEAR_EXACT_SOURCE_PREPARATION_ONLY**, 21 retained mock checks, no rerun here.
Actual interpreter/staging, provider Start and fixture identities remain pending.
Their durable status files are that directory's `STATUS.md` and
root `.tmp/control-usb-provider-review/status.json` / `source-findings.md`.
The earlier provider plan is commit `9b9e6d76a165188a5b844c05b309ef9a0190695e`;
its original unverified-root statements remain historical.

[Source identities](usb-active-recovery-source-review.json) pin twelve inspected
repository inputs and four Android 16 platform sources. All six inspected app
files matched frozen e4. The backend remains
[qa_recovery.py](../../../scripts/qa_recovery.py),
[qa_recovery_mcp.py](../../../scripts/qa_recovery_mcp.py) and
`scripts/qa/mcp-provider-fixture/feature_flow.py` (root snapshot),
with hashes `8cd277547dbeb00ca0ee3eb7c9de4a3c44900c72b1736d2657b2c577819ba7e2`,
`4563b022aca5530b4dd76eb19d1117af11a081215f23ac81ed3848173f8887b8` and
`edd45d8106a3e886ae98d2eb4b0ce8c5ba0ec612f7b161d395bf7bc3b53cceef`.
The [original CM recipe](recovery/README.md) and its failures remain unchanged.

## Concrete next path after performance

1. **Establish the original execution environment.** Verify an existing Android
   Python executable's exact path/hash and actual UID0 execution; host Python or
   host UID0 is not equivalent. Stage the exact scripts/dependencies as regular,
   single-link, root-owned, non-group/other-writable files. Use a fresh canonical
   root-owned 0700 private directory and the existing locked/fsynced 0600 journal
   rules. Do not install an interpreter or relax these checks implicitly.
2. **Admit a genuine normal session.** Current empty ChatGPT configuration cannot
   start credential-free. Frozen `PhoneActivity.start(local=true)` calls
   `ensureTunnelConfigured`; `PhoneTunnel.hasConfiguration` requires a real
   selected ChatGPT or Cloudflare configuration. Root must arrange the genuine
   provider configuration, normal Settings Apply/Android Start, notifications and
   saved local-controller admission. The original `qa_token` reads only QA's
   generated local bearer into memory on-device; **no phone-to-host bearer export
   or clipboard extraction is needed**. Do not seed records or use fake provider
   credentials. UID0 does not establish any of these application prerequisites.
3. **Finish provider prerequisites separately.** Resolve the exact fixture APK,
   dedicated UID/first-install identity and normal Control/provider consent.
   Preserve all positive/negative/queued/stale-route checks in the original
   feature-flow lane. Choose an explicit pre-update checkpoint with an existing
   normally approved fixture still active; record which feature-flow phases have
   actually completed. The recovery client must not create that grant itself.
   The complete positive feature-flow scenario ends **revoked**: finishing that
   scenario does not leave an active recovery fixture. A distinct normal active
   admission must precede the replacement case; never reset/regrant afterward.
4. **Take an active-before snapshot and real operations.** Run the original strict
   snapshot, authenticated Android exec/file exercise and an authenticated fixture
   status call. Keep the synthetic filename/hash for post-update readback. Require
   actual kernel listener UIDs/loopback addresses, active foreground service,
   persisted run grant, package/UID and process identity. Missing metadata is a
   held gate, not an empty successful sample.
5. **Replace the same signed f233 APK once.** Use a separately reviewed exact-QA
   replacement dispatch (`pm install -r --user 0`), with durable unknown-before-
   submission and terminal/drained receipts. The f6 fresh installer uses `-R`
   and is not this operation. The observer-replacement helper offers transport
   and receipt patterns, but targets a different package and must not be reused
   unchanged. No uninstall, clear-data, downgrade or permission-grant flags.
   This is same-artifact replacement recovery, not cross-revision migration.
6. **Observe autonomous recovery, then reconnect fresh.** Do not press Start,
   launch the service or send a synthetic replacement broadcast. Require a new
   QA process, restored service/listeners and unchanged permitted state through
   the original `compare --active`. Open a **new authenticated MCP client/session
   and mode scope**, discover the preserved active fixture and call read-only
   `fixture_status`; verify fixture identity/generation/counters and read the
   pre-update synthetic file. Retain new receipts privately. Do not reuse old
   session/context/route/proof values, reset the fixture or regrant after update.

The original `Flow` is not a drop-in post-recovery validator: it persists session
and mode scope, rejects pairing changes, and its baseline requires every fixture
inactive. A separate reviewed verifier must perform fresh discovery of the
already-active fixture, retaining the same authentication, ownership, exact tool
schema and receipt rules. Pending/unknown operations cannot replay. Close only
the new owned session, then perform normal QA Stop and its negative recovery
check as a separately recorded phase. No fixture reset can manufacture continuity.

## Why replacement is the first recovery case

`BridgeRestartReceiver` handles the real `MY_PACKAGE_REPLACED` broadcast;
`systemResume` checks the persistent grant and notification/settings admission.
`BackgroundRunGrant` requires the same boot, increased package update time and no
user-stop/revocation. Android documents replacement with retained data and the
replacement-broadcast foreground-service exemption, but the actual OEM result
must still pass the checks above.
[Package manager](https://developer.android.com/tools/adb#pm),
[foreground-service restrictions](https://developer.android.com/develop/background-work/services/fgs/restrictions-bg-start).

| Other route | What it can establish / why it is not the first case |
| --- | --- |
| Normal QA Stop then Start | A newly authorized functional session; Stop revokes the old grant. Not automatic recovery. |
| `am kill` | Unsuitable: Android 16 uses `REASON_USER_REQUESTED`; frozen e4 on API36 treats that as user-stop and revokes. Foreground-service processes may also be spared. |
| `am force-stop` | Separate negative user-stop case, not system-interruption recovery. |
| `am crash --user 0` for exact QA | Platform shell permission route exists, but crash handling/UI and OEM restart behavior are unverified; exit 0 is not proof a process died. Defer rather than substitute it for the pidfd test. |
| Existing root pidfd interruption | A later separate case once active prerequisites and actual pidfd support pass. Preserve every exact identity/recheck/protected-PID guard in the original recipe; never fall back to numeric-PID kill, killall or a broad scan. |

These distinctions follow Android 16
[ActivityManagerService](https://android.googlesource.com/platform/frameworks/base/+/refs/tags/android-16.0.0_r1/services/core/java/com/android/server/am/ActivityManagerService.java#3649),
[shell crash dispatch](https://android.googlesource.com/platform/frameworks/base/+/refs/tags/android-16.0.0_r1/services/core/java/com/android/server/am/ActivityManagerShellCommand.java#1666)
and [crash scheduling](https://android.googlesource.com/platform/frameworks/base/+/refs/tags/android-16.0.0_r1/services/core/java/com/android/server/am/AppErrors.java#514),
plus the pinned app grant/exit source. No such command was executed here.

## Checks that remain mandatory

Shell public package/APK/AM samples remain useful preservation evidence, but do
not replace private QA hashes, kernel process birth or socket UID provenance.
The existing snapshot intentionally requires Android root; its private-file,
proc and socket operations also need actual filesystem/SELinux access. The
original `compare` requires observed production process and owned 8765/8766
listeners: if unavailable on USB, that strict gate stays unresolved. Do not turn
matching empty public samples into a pass or start production merely to satisfy
the collector. Preserve bounded QA observations separately.

Both MCP POST and session DELETE stay on-device loopback, with ownership guards;
no host HTTP fallback. Local MCP success is not external tunnel proof. Private
credentials, journals/proofs, unrelated dumps and screenshots stay out of public
archives. Root alone executes subsequent work; no RD process scan or access to
protected PID21768 is part of this plan.

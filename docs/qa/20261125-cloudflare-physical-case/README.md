# One temporary Android Cloudflare UI case

Source-only candidate on exact Control `00c58b9e7109961dbf64d86209b78643880f52d7`. No production/build files changed. No Android compilation, device, network, real token access, staging, install or runtime result. New app/test APK identities remain **null** until a later actual build/seal. This is ready for independent source review, not a runnable artifact handoff.

## Exact entry

- Runner remains `dev.aicore.app.phone.qa.ControlPhysicalRunner`.
- Selection: `dev.aicore.app.phone.qa.ControlPhysicalCloudflareTest#normalSettingsStartOAuthAndStop`.
- Mode: `cloudflare-temporary-ui`; contract: `control-cloudflare-temporary-ui-v1`.
- Same existing physical artifact argument set plus geometry and external-floating-fresh-v3 reference. No token/path/URL command-line arguments are added.
- Reuses the existing single externally launched fresh task/nonce ledger, physical window/geometry/focus/base-window and selected-IME guards. No recreation ticket, alternate Activity, instrumentation launch, generic mode or implicit permission grant.
- Old IME/perf/major/browser tests and helpers are unchanged. Runner/contract changes are exact new-mode branches and conditional Stop evidence/close protection; `source_checks.py` reconstructs both parent files exactly after removing those additions.

## Concrete normal path

1. Before launch/private input: QA ports18766/18765, unlocked user, no current session/native listener/OAuth listener/tunnel/cross-app owner/background profile/restoration/unrevoked grant; both Cloudflare storage records absent; no settings recovery. Existing notification and Android accessibility/control prerequisites must already hold. Missing permission/service is a HOLD, never an authorize/grant action.
2. Retain existing controller/native-controller/ChatGPT/tunnel record bytes **only in private test memory** for comparison. No generic rollback capsule, preference writer, export archive or hash of those contents. Normal store reads use the application's storage API (including its existing AtomicFile recovery behavior).
3. Root launches one fresh qualified task with exact nonce. Normal semantic Settings action; wait for loaded enabled provider choice and disabled Apply; reject a visible Undo/draft indicator. Fresh-process/non-recreated owner excludes inherited Activity draft state. Choose Cloudflare through its actual public semantic action. All three uniquely labelled editable fields must be enabled and empty.
4. Read fixed connector input through private UiAutomation descriptors, generate new owner key in private memory, then normal public ACTION_SET_TEXT for connector/origin/owner fields. No private View indices/reflection, no global IME input, no loadUrl/direct tunnel/native startup. Existing application edit callbacks and secure-window policy run normally. Test makes no screenshots/hierarchy dumps during credentials.
5. Immediately before normal Apply, recheck original inactivity/Cloudflare absence and preserved records. Wait for Home Start and exact committed Cloudflare values through read-only application getters. Publish only nonsecret phase/booleans. New config and selected provider intentionally remain private after completion.
6. Write the generated owner key once to the fixed private output. Normal Home Start once. Require the exact sole local PhoneSession object, Android target, connected/background service, OAuth/native listener, actual CONNECTED PhoneTunnel, and admitted app-control transport/owner. This exercises production normal Start -> LocalPhoneBridge -> PhoneBridgeAuthentication.startWithAuth -> PhoneTunnel; the test does not call these mutation APIs.
7. While root performs the external OAuth/plugin operation, wait on one fixed nonce-owned completion input. QA input is suspended during external focus; retained task/object/nonce/current session/background state remain required. Return to the same positively owned focused window is required before normal Stop. No task relaunch, timeout, repeated Start, automatic click or unknown replay.
8. Finally, normal Stop once for the exact session, then require the entire original inactive predicate. Pre-existing private record bytes must still match; generated config/controller/OAuth records may remain **intentionally new and stopped**. No claim of byte-exact original overall state. Wipe owned byte arrays; immutable Strings/stream-buffer copies cannot be guaranteed erased from the VM heap.
9. Only after Stop proof, request one owned task close and await actual destruction. An unverified Stop/foreign session/owner loss prevents task close and yields explicit cleanup debt; it does not stop another session or hide a running service. Final case result follows cleanup. Existing live final ledger, late-negative rejection, actual terminal and BOTH raw EOF requirements remain mandatory for any future outer binding.

The test uses the reused `browser_*` one-owner counters solely as lifecycle counters; they do not attest Browser page behavior. New `cloudflare_*` results are separate. A root `SUCCESS` completion is a root assertion, not independent OAuth/browser/network proof. Root's external evidence must establish the actual plugin/login result. Tunnel CONNECTED is not public-origin reachability proof.

## Fixed private descriptor protocol

Root owns provisioning in an exclusive fresh private namespace:
`/data/local/tmp/control-cloudflare-physical-<exact32lowerhexnonce>/`.
The directory must be actual shell UID2000/mode0700 and nonsymlink, with stable device/inode/type/link descriptor across operations. Only:

| Name | Direction | Contract |
|---|---|---|
| `connector.token` | root -> test | Existing shell UID2000/mode0600/nlink1 regular file, original ASCII token bytes, no trim or newline normalization, <=8192 bytes. Test reads once. |
| `owner.key` | test -> root | Must not exist. Noclobber single creation,0600/UID2000/nlink1,64 lowercasehex bytes, fsync; owner bytes exclusively stdin to private shell FD, not argv. Unknown outcome is never replayed. |
| `completion.txt` | root -> test | Optional until root publishes; same0600/UID2000/nlink1 rule. Exact nonce + newline + `SUCCESS` or `ABORT` + newline, nothing else. Root writes atomically while preserving private parent; no secret payload. |

Root must transfer the authorized host token privately; **this implementation never reads the host token file**. No real secret contents, hashes, lengths, file payloads, OAuth owner key, original record bytes, hierarchy or private command output enter instrumentation receipts/logs/archives. Tests use synthetic bytes only.

`executeShellCommandRwe` supplies private stdout/stdin/stderr descriptors; the source closes stdin, reads bounded private output plus a fixed nonsecret metadata success marker to both EOFs, pins parent identity and validates file metadata. This public API does not supply an independent process exit code; the implementation never invents one. Malformed/missing markers, partial reads, excessive output, changed parent, foreign permissions or transport exceptions are sanitized UNKNOWN and stop the case. Completion missing is a read-only poll, not a mutation retry.

Shell checks cannot make path/metadata observations atomic against a concurrent shell/root actor. Exclusive root custody of the nonce directory and unchanged staging content is a required runtime contract. Runtime support for the actual Android shell tools, RWE transport and SELinux policy is untested; failure holds without chmod/privilege repair. No generic command/path interface is exposed.

## Host evidence / remaining review boundaries

`host-controls-01`: actual new Java guard/private-IO source compiled against small fake UiAutomation/ParcelFileDescriptor stubs, **21 cases /158 assertions PASS**. Exact tuple/geometry/nonce, original token shape, nonce completion, all mutation once-state, file/parent permissions, private-only data channel, absent completion, parent change, partial/unknown streams, malformed terminal, bounds, and no replay are exercised. Stubs never execute shell or Android. This is not Android compilation, shell/OEM/RWE/credential/UI/cleanup runtime validation. Old tests were not rerun.

`source-checks-01`: exact parent reconstruction plus production/build and retained helper/test equality; admission-before-Apply, normal one-use Start/Stop and Stop-before-close-before-final-result ordering. These are static controls, not a delivered UI proof. The Kotlin test and modified Android runner/contract remain **uncompiled and NOT_RUN** in this lane. Independent review and a future legitimately sealed test build must catch any Android type/link/runtime incompatibility.

No outer operator/collector is made runnable here. A later exact new-mode binding must retain actual raw stdout/stderr/terminal/EOF, fail on every startup/case/late lifecycle negative, require Stop and one-created/one-destroyed/one-close/zero-debt final lifecycle, and never feed this mode to the old browser/major acceptance parser. No current app/test hash or prior runtime acceptance is transferred.

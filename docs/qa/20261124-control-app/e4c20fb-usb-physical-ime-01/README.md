# USB e4 physical IME: bounded actual pass

The retained actual USB attempt **passes the existing IME binding/visibility check
and synthetic app `InputConnection` edits/NEXT/DONE**. This is **not
keyboard-generated typing or performance acceptance**. Root operated the device;
this archive only reads completed host evidence.

The exact named JUnit case
`ControlPhysicalImeSmokeTest.actualEmptySettingsEditorBindsExistingImeOnPhysicalDisplay`
passes **1/1**, with `Time: 1.167`, `OK (1 test)` and instrumentation terminal **-1**.
The host shell terminal is **0**, with empty stderr, no driver errors and the
single external launch consumed. JUnit duration is a reported test duration,
not an end-to-end latency or performance result.

- [Raw stdout](receipts/instrument.stdout): **26,485 bytes**,
  SHA256 `507fc598e6c41948b3b89eb2ef2834923fb21a8c5f2a7d40c83c2aa932df69c4`.
- [Raw stderr](receipts/instrument.stderr): **0 bytes**,
  SHA256 `e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855`.
- [Driver terminal](receipts/terminal.json): SHA256
  `b748b32e20ccf46d5ef3e5871377c5e426100838eecd481204198a7c514455a2`.
- [Root reconciliation](receipts/root-reconciliation.json): **16/16 true**,
  SHA256 `272ad16830e86a8279e6a669308e1c4d653b11c4073919609cea694ceefa1ef2`.

The terminal's earlier `runtime_acceptance: pending_complete_root_review` is
preserved verbatim. The later root reconciliation supplies
`bounded_physical_ime_pass`; neither record is rewritten or promoted into wider
acceptance.

## Exact identity and geometry

| Item | Bound value |
| --- | --- |
| Signed QA target | `f23305fa1652303d7d1855ffece459188a9dafc9c168459f54f138badf023c4e` |
| Target source | `e4c20fbc9f47c9e24ac130fb42bb85cf97798ed9` |
| Signed observer | `a78a1dfa20f36fe1a28a1cf936b2b5cad0a246265db1aebc7f25ca314bfa3be6` |
| Observer source | `dd3080a48a7a317eb1b7935ba13021ab46a8fe1a` |
| Library | `e17bec64e38a2d4f1758f993dc1199a57b321a1a` |
| Shell helper JAR | `8ad24562bf0d4c66a221744b9f6670f56003989783ff20ec0bc580cf32401284` |
| Actual driver | `10197bb97a55c608bade4c76a2e4e6e39998065ab9ad2c99f58a47192160ac90` |
| Device | USB `MZONCYTO5DW8Y9S8`, SDK36, user0, shell UID2000 |
| Target / observer UIDs | 11519 / 11522 |
| Window | **1000 x 1600 / 421 dpi / rotation0 / display0**, bounds **[40,300,1040,1900]** |
| Contract | `external-floating-fresh-v4`, `control-physical-ime-v1`, `ime-smoke` |

The [profile](receipts/profile.json), [admission](receipts/admission.json) and
[invocation](receipts/invocation.json) retain exact parameters and nonce binding.
The [probe](receipts/probe.terminal.json) reports `launched:false`, and the
[one launch](receipts/launch.terminal.json) reports UID2000 and `start_result:0`.
Their original unknown-before-dispatch receipts and the instrumentation unknown
receipt remain in the packet. They are historical records, not replay permission.

## What was actually observed

The selected existing IME is
`org.futo.inputmethod.latin.playstore/org.futo.inputmethod.latin.LatinIME`.
The actual empty Settings editor is focused and served, the IME is accepting
text and visible, and the observed bottom inset is **305 px**. No IME was selected,
enabled or configured by this archive.

The subsequent synthetic app-side protocol checks report composing replacement,
selection/commit/delete, NEXT focus and DONE hide verified. The draft is restored
empty. The raw stream explicitly records
`physical_evidence_scope=direct_app_input_connection_protocol` and
`physical_real_ime_composition_exercised=false`. These calls do not demonstrate
keyboard-generated input, real-keyboard composition, accessibility use or typing
performance.

One owned task **37082** and one owned Activity are recorded. The stream reports
zero rejected creations, zero observed focus losses, complete launch contract,
`physical_cleanup_complete=true` and unchanged IME selection. The
[before](receipts/before.json), [pre-dispatch](receipts/pre-dispatch.json) and
[after](receipts/after.json) samples preserve device identity, target/observer
identity, selected IME, focus and external Activity fingerprint. Reverb task36490
has the same focus identity at both endpoints. Production package/APK/primary
process/service samples are equal, with no production process/service records in
these retained endpoints. This is point-sample preservation, not continuous
isolation or private-data migration proof.

The archived driver makes `after.json` only after its observation guards return,
including absence of QA task/window references, no active instrumentation, hidden
IME, recording/keyguard checks and expected display configuration. Cleanup is
supported by the runner flags and that successful after observation; no new device
query was made by the archivist. Numeric windowing-mode availability and
independent visual-scale verification remain **false** in the runner evidence;
these fields are not silently upgraded.

## Archive and provenance limits

All **16 exact files / 55,115 bytes** from the completed RD directory are retained
without alteration under [receipts](receipts/). The
[source inventory](source-inventory.json) binds their actual RD hashes and modes.
The only remote action was a bounded read of:

`/mnt/downloads/dev/ai/control/.worktree/e4c20fb-final-rd/.tmp/usb-qa-e4-20261124/physical-ime-01`

The [exact driver](sources/run_ime.py), its
[source review](sources/run-ime-peer-review.md) and the
[original manual-fit input](sources/manual-fit-original-input.json) are small
local supporting copies. No APK, JAR, screenshot or large archive tree is duplicated.

The driver reserializes JSON inputs when saving snapshots. Accordingly, admission
hashes bind the original input bytes, not necessarily the differently formatted
`receipts/profile.json` or `receipts/fit.json`. The original fit SHA825c9057 is
retained separately and is JSON-equivalent to the saved fit snapshot. The exact
original profile bytes are not supplied by this attempt directory; its declared
input hash remains an original-driver binding, not a claim that the reserialized
snapshot has the same byte hash.

Related immutable evidence:

- [Observer replacement](../e4c20fb-usb-physical-observer-update-01/README.md).
- [Two-app offline observer proof](../common-v8-usb-dd3080-proof/README.md).
- [Standalone floating helper build/staging](../e4c20fb-usb-floating-helper/README.md).

Offline symbol identity does not prove invocation, reflection/access, frame
producer coverage or loss, clock qualification, timings or performance. The
proof's five unverified hidden SDK methods and historical baseline-configuration
gap remain explicit. This bounded IME result is not active recovery, physical
performance, whole-flow or production acceptance.

[Archive validation](archive-validation.json) checks hashes, parseability and
consistency of retained evidence only. It runs no app/helper/test/build/device
work. Root owns the qualification document; it is unchanged by this archive.

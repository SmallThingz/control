# One normal Settings gear tap — source for Boole via root

Final helper: `settings-click-guard.py`, **21,881 bytes**, SHA-256
`92dcfbdbd053768b8c770778207308003687836b1ee64d865aaa6df38f263063`.
Final retained synthetic checks: **19/19 PASS**, zero failures/errors, at
[settings-click-guard-checks-v3/report.json](settings-click-guard-checks-v3/report.json),
SHA `7b16c75dbf8c8da99e2c032ae071d8ce7796d2a6540dbc817d8c4e4480ad8ce8`.
This is source/mock preparation only. No CM/RD action, real screenshot read,
phone image transfer, tap, app source change or build occurred. Root alone
operates the phone; route this exact source/hash to Boole for peer review.

## Exact authorized surface and action

The QA package is `app.smallthingz.control.uiqa.cloud`, APK f233, source e4/e17.
The only input command is `/system/bin/input -d 0 tap 779 385`. The helper never
opens an Activity, restores/resizes/repositions a window, changes focus first,
modifies security flags, grants permission, fills credentials, sends an intent,
retries, polls for eligibility or signals a process. It performs one attempt.
The currently hidden external state must HOLD, not be repaired by this helper.

Target: task8831, ActivityRecord167045163, PhoneActivity, observed PID17791.
UID is resolved dynamically from the exact installed QA package, then matched
to the original private launch sample and current InputDispatcher ownership.
The process start ticks must match the historical after sample. A replacement
process, Activity, task, launcher-origin change or second QA Activity holds.
Only the **already QA-focused**, visible, freeform, focusable normal window is
accepted. Foreign focus holds; the helper does not focus the window first.

Physical QA frame: `[0,250,854,1616]`; logical bounds `[0,250,1220,2202]`,
1220x1952 /464dpi /rotation0. Live task, Activity configuration, WindowState,
focus and InputDispatcher records must agree with the original window and this
exact identity. Hidden/fullscreen/not-focusable/secure/unknown states hold.
Any higher input window's frame/touch region intersecting the QA crop holds,
even when its pixels happen to be identical. Unsupported or ambiguous dump
formats also hold. This strict parser has not been exercised on the actual CM
dumps by this task; it may require an evidence-backed parser correction, never
an automatic fallback, if the OEM format differs.

## Reference and launch provenance

The reference stays phone-only at
`/data/local/tmp/control-qa-active-recovery-20261124/final-e4-visible-home-v2/first-window.png`.
Pinned SHA: `ab169303b0212d2ab0bbf6a740ab3d59b85cd18ee7ac83d292c25d7ce82e31d1`.
Root grounded the gear center and personally reviewed the image. The helper
loads the reference only after its exact hash/private file checks, converts
both images to RGB, and compares **every pixel of the entire QA frame**, with
no tolerance, perceptual threshold, resizing or selected-button-only shortcut.
A change at the far edge of the crop holds. Changes outside the QA crop are
not a generic whole-phone-idle gate; screenshot dimensions still must match.

The required historical files under that same Home v2 directory are:
`invocation.json`, `launch.json`, `owned-activity.json`, `after.json`,
`new-task.json`, `input.txt`, `windows.txt`, `displays.txt`.
Root must bind their real SHA-256 values in the admission before running.
No history hashes are invented here. The helper checks the actual launch nonce
against the launch result, the exact root launch argv/rectangle/helper/app/source
pins, successful launch result, root0/com.android.shell provenance, original
activity identity, boot, UID, PID and process start ticks. It validates the
historical window records through the same parser as fresh records.

## Private staging and runtime admission

Use existing `/data/local/tmp/control-qa-active-recovery-20261124` UID0/mode0700.
The helper inputs and Home history must be regular UID0, single-link, 0600/0400
files; directory traversal uses held descriptors and rejects symlinks. The
reference/history directory must also be0700. Reused modules are hash-pinned:

- `qa_recovery.py`: `8cd277547dbeb00ca0ee3eb7c9de4a3c44900c72b1736d2657b2c577819ba7e2`.
- Private I/O `run-headless-e17-v1.py`: `5fd25c4ffe6f0b26a42eee06065132639a52a410c586434ac6de55787c384fe5`.

Pillow must be available to root's existing Python. No install is performed.
CLI requires `--private-io`, `--admission`, `--admission-sha256`, `--attempt-dir`.
The new attempt must be a direct staging child named
`final-e4-settings-gear-<fresh-name>`; existing attempts are never reused/deleted.
Outputs use held directory descriptors, exclusive0600 files, directory0700,
umask077. All screenshot/tap streams and the intent receipt are reserved before
the final guard. No overall timeout or CPU cap is imposed.

`settings-click-guard-admission.example.json` is a **non-runnable schema example**.
Its approval, attempt, boot, timestamps and eight history digests are null.
Root fills actual values only: schema `control-e4-settings-gear-admission-v1`,
explicit authorized=true for this one tap, exact attempt/app/reference identity,
current boot, and a fresh interval of **at most120000ms**. No automatic approval,
freshness renewal or defaulttrue exists. The helper also checks monotonic elapsed
time so a wall-clock rollback cannot extend the admission.

## Dispatch and evidence boundary

After public QA/production sample and provenance verification, two read-only
identity/window samples must match. Each samples current recording state and IME
and rejects active recording or a shown IME. Then a private fresh screencap is
completed and compared with the reference. After the final pixel comparison,
only the in-memory admission clock check precedes the one input submission;
there is no new Android read, helper hash read, file creation or receipt write.

Android screencap and input are separate operations, not an atomic transaction.
This implementation cannot prove that the surface stayed unchanged after the
last sample. It does not claim atomic or continuous isolation. Root peer review
must assess this inherent race against the authorized one-tap fallback.

After any possible tap submission, one private after screencap and public sample
are attempted. No restoration, second tap or automatic semantic navigation is
performed. The receipt preserves child exits/PIDs, unknown submission state,
output hashes/modes and fixed error codes. Captures/stdout/stderr stay private;
preallocated zero-byte files are not successful capture evidence.
Exit0 means only a known completed tap command with retained evidence;
`settings_verified=false`, `test_pass_claimed=false` and manual review remain
explicit. Exit2 is pre-input HOLD, exit1 is a known command/evidence failure,
exit3 is unknown. Never replay an unknown; root reconciles without automatic
cleanup and manually reviews Settings using the after image.

## Offline verification

Final command:

```sh
python3 -B .tmp/control-final-e4/test_settings_click_guard.py --output .tmp/control-final-e4/settings-click-guard-checks-v3
```

Retained fixtures/mocks cover exact matching/one dispatch, a one-pixel change
far from the gear, changes outside the crop, geometry, hidden/fullscreen state,
foreign QA Activity, foreign launcher, not-focusable/secure flags, overlay,
foreign/changing focus, recording, IME, expiry after capture, ambiguous input
submission without repetition, launch nonce/process continuity, and explicit
admission/120s boundary. Tests use UID12345 to avoid treating10716 as authority.
They never call Android and never use the actual phone image. CLI help exits0;
missing required flags exits2. The existing69 wrapper tests were not rerun.

V1 retains17 passing scenarios with exact original source/harness. V2 retains19
passing tests after descriptor-based private reads and output hashes. V3 keeps
the same19 tests and adds child PIDs to runtime receipts for unknown-outcome
reconciliation. All three results remain separate, with no rewritten failures.
The initial test-file construction had a quoting SyntaxError before any test
file or runtime action; the corrected construction is the retained harness.

Format references used during review (not proof of CM compatibility):
[WindowState dump/visibility](https://android.googlesource.com/platform/frameworks/base/+/refs/heads/main/services/core/java/com/android/server/wm/WindowState.java),
[InputDispatcher window dump](https://android.googlesource.com/platform/frameworks/native/+/refs/heads/main/services/inputflinger/dispatcher/InputDispatcher.cpp).
The concrete MIUI input row shape also comes from the retained107 selected-window
projection; all current e4 runtime eligibility still must be verified on device.

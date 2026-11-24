# Actual e4 USB private normal-resume, attempt 01

**One bounded normal-resume test passes on the actual USB handset:** JUnit
`OK (1 test)`, reported duration **2.447 seconds**, shell exit **0**, output drained,
empty stderr. This is functional evidence for QA **f23305fa…**, private observer
**2fc8d4c9…**, app **e4c20fbc…** and library **e17bec64…**. Production readiness,
physical IME, performance and CM recovery remain unaccepted.

The complete [raw stdout](normal-resume-01/instrument.stdout) is **38,135 bytes**,
SHA256 **`3b4470d375b9348faef21bb8e85251f1cab5dbec69fea621ba69c5f7967b58a3`**.
The independently read stream contains one test start and completion, final
`INSTRUMENTATION_CODE: -1`, and all **27 phases**: artifact identity plus consecutive
sequence **1-26**. The terminal receipt remains unchanged, including its original
pending-reconciliation label; the later root reconciliation is a separate record.

## Exact selection and runtime evidence

Whole class `dev.aicore.app.phone.qa.ControlNormalAppResumeTest`, method
`postOnboardingDraftRecreationAndPreferencePersistence`, mode `normal-resume`,
contract `control-normal-app-v1`. Runtime identity verifies:

- QA `f23305fa1652303d7d1855ffece459188a9dafc9c168459f54f138badf023c4e`, UID11519.
- Observer `2fc8d4c993514f9ad04879a3e6c22752b85c75997812d1c027c0d99a726ce3a1`.
- Matching certificate `52e99e059ac6720c9e09ff33766dca5eb90d97cead0ffa3566c60f18c7d01654`.
- Operator source `e4c20fbc9f47c9e24ac130fb42bb85cf97798ed9`, library
  `e17bec64e38a2d4f1758f993dc1199a57b321a1a`, supported by the separately
  [accepted exact observer proof](../private-e4-2fc8d4c9-proof/README.md).

The runner records private display **547**, flags **6276**, **four owned Activities**
and `owned_display_released=true`. All normal-resume phases complete: actual empty
loaded credential editors and disabled Apply/requests-off preconditions; synthetic
draft retention across Activity recreation and Undo; normal Apply and Activity
relaunch persistence; restoration through normal Apply and a further relaunch.
This does not exercise physical typing/IME or requalify fresh onboarding.
The JUnit duration is not a performance measurement or threshold pass.

The original host command, unknown-before-dispatch record, actual admission,
device/installed target checks and separate terminal are retained under
`normal-resume-01/`. `plan.json.admission` is the held schema template; actual
authorization is `admission.json`, whose raw hash is bound by the plan and unknown
receipt. Host driver b38 and engine f6 source snapshots are retained under `sources/`.
No method filter, execution/output cap, retry or repair was added.
The separately archived [driver controls](../e4c20fb-usb-normal-resume-driver/README.md)
and [observer installation](../e4c20fb-usb-private-observer-install-01/README.md)
retain their own host-test/install scope; this packet supplies the actual run.

## Closure transition remains a separate failed check

Before instrumentation root issued **one** `/system/bin/am stack remove 37023`
for its exact USB user0 QA task, Activity182488293/window17ce62a. The original
[closure terminal](owned-task37023-close-01/terminal.json) is exit0 with empty
stdout/stderr, but its first post-sample still contains the task/Activity/window.
The original immediate-absence assertion therefore **fails**; it is not converted
to a successful immediate closure by the later run.

The preserved [first post-projection](owned-task37023-close-01/after-projection.json)
shows Activity `STOPPING`, `finishing=true`, task visibility false, window
`isVisible=false`/`isOnScreen=false`, and no QA input target. Some Activity visibility
fields remain true during that transition. The original source and exact projection
independently reproduce the failed absence predicate; the original host traceback
was not present among these retained files and is not invented here.

The later [settled projection](owned-task37023-close-01/settled-projection.json) and
[closure receipt](owned-task37023-close-01/closed.json) are separate read-only
reconciliation, with no second removal. Root reports the task settled absent.
The saved projection independently contains no QA Activity/task/window/input
references. Its production sample equals the original pre/post production fields.
The external Activity baseline explicitly begins **after closure**, not before
the transition failure. Neither the original failure nor other historical failed
attempts is superseded by this pass.

## Post-run reconciliation and limits

[Root reconciliation](normal-resume-01/root-reconciliation.json) reports all ten
checks true: device identity, external Activity records, IME, one-test result,
no active instrumentation, complete phases, primary focus, absent private display,
production public samples and absent QA tasks/windows. It explicitly records
`production_ready:false` and `physical_ime_performance_acceptance:false`.

Independent comparison of retained files verifies identical settled/post-run
selected projections, unchanged device and production fields, QA projection
emptiness and inactive instrumentation. The recorded primary focus remains Reverb
task36490/Activity56745564/windowa694aec. Recorded IME entries match, with FUTO
selected and `mInputShown=false`.

The public packet does **not** include full pre/post external Activity inventories,
full display inventories or original IME dumps. Thus external-record preservation,
display547 absence and original IME observation remain attributed to root's
reconciliation; this archive cannot independently recompute all ten checks from
raw device dumps. Runner release is independently present in raw instrumentation.
Production collection is filtered public metadata with explicit completion markers,
not private-data preservation, kernel process-birth proof or continuous isolation.
Production processes/services are empty in these samples. CM task8831 is outside
this USB operation and no CM result is inferred.

## Archive verification

All **25** retained attempt/closure/root-evidence files (**87,885 bytes**) were read
through DC on the RD host and copied byte-exactly after UTF-8 decoding, with all
source byte counts/SHA256 values independently checked. No truncation/redaction
was applied to stdout. Three exact host source snapshots are also retained.
`source-manifest.json` indexes original paths; `manifest.json` binds archive files.
Run `python3 -B verify.py` from any directory for local evidence checks only.
`validation-01.json` records the archive verification, not a repeated Android test.
No phone call, app/build action, input, cleanup or test rerun was made by the archivist.

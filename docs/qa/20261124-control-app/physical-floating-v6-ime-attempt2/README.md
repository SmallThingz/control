# Physical floating v6: IME attempt 2 failed before visibility

**FAILED: one JUnit test, one failure**, in **1.444 seconds**. The normal fresh
instrumentation process used app **`9beca481…`**, observer **`6f6a6f80…`**, and
one external helper launch. `verifyWindow` rejected the selected
**1220 × 1830 px / rotation 3 / density 464 / display 0** contract before the
app's `onCreate` and before the harness's visibility/editor phases. This is not
an IME pass, app-layout pass, performance result or active-recovery result.

The outer process exit code **0** and terminal `INSTRUMENTATION_CODE: 0` do not
override **`FAILURES!!!` / `Tests run: 1, Failures: 1`**, test status **-2**, or
`physical_launch_contract_complete=false`. The original summary has no `passed`
field; [verification.json](verification.json) records the derived outcome as
`FAILED`.

## Evidence and privacy projection

[Raw stdout, gzip](device-ime-attempt2-stdout.txt.gz) losslessly preserves
**18,927 bytes**, SHA-256
**`f33cbb6af5d4193919df81d06960348522e79118c1a16f4c924111a9c179e92b`**.
It includes the full failure stack and runner diagnostics.

[Device receipts](device-ime-attempt2-receipts.json) retain all **14 objects**
with one explicit privacy transformation: `preflight.json.focus`, containing an
unrelated foreground Window/Activity identifier, is replaced by its line count
and SHA-256 fingerprint. Every other object is unchanged. This is a **derived
receipt**, not a byte-exact original envelope. The original remains local at
`.tmp/control-common-physical-floating-v6/device-ime-attempt2-receipts.json`,
**9,217 bytes**, SHA-256
`4a96903f9d63bc48b1d256e6268d627f2b0d7e0885596940459f078723c9dc2d`.
[manifest.json](manifest.json) distinguishes source and derived hashes.

No credential token or authorization-proof values were found. The public
selected-IME component and launch-correlation nonce remain in the transcript;
no IME text, credentials, full system dumps or screenshots are archived.

## Invocation, source and requested reference

The [physical-v6 build bundle](../physical-floating-v6/README.md) already retains
source, signing, models, mapping inventory and symbolic ABI evidence for observer
**`6f6a6f80198a9eb83a82e72f3909657b5c0e429c5628faa3c65fa4eea1fe6fa5`**,
824,097 bytes, built from **`40026341254ecc67141203a7efc0407cdaa5ab94`**.
No observer or app build was performed for this archive.

App identity is
**`9beca4817e478905cc541a1e2905eee2cf16d45b8aff810d25f121223067b499`**,
QA package `app.smallthingz.control.uiqa.cloud`, UID **10709**, version **36**,
app source `0948e62a0f6edccc3f3e08d0c52c616c10986b26`, library
`b264272fba049b51ff157d997f3599c96a60fcba`. This run does not execute the newly
integrated description/mode/MCP feature candidate.

The receipt retains exact `/system/bin/am instrument -w -r --user 0` argv,
without `--no-restart`, and nine arguments including the fixed floating JSON:

```text
runner: app.smallthingz.control.uiqa.cloud.test/dev.aicore.app.phone.qa.ControlPhysicalRunner
class: dev.aicore.app.phone.qa.ControlPhysicalImeSmokeTest
method: actualEmptySettingsEditorBindsExistingImeOnPhysicalDisplay
controlqa_mode: ime-smoke
controlqa_contract: control-physical-ime-v1
controlqa_floating.version: external-floating-fresh-v2
```

The [exact public collector](run-physical-ime-v6-attempt2.py.txt), **7,265 bytes**,
SHA-256 `231a4775e896c1110642c2fa0fa65ddd6803a6678391db307c6f362c1cfc4d2c`,
also records the successful test installation command:

```text
/system/bin/pm install -r /data/local/tmp/control-qa-active-recovery-20261124/control-physical-floating-v6-test.apk
```

The install receipt has exit 0 and `Success`, but no argv; the exact command
above is attributed to the supplied collector. This historical `.py.txt` was
not executed during archive work. Its local `qa_recovery.py` dependency hash
was measured after the run, not attested on the phone before execution.

The helper probe reports `launched=false`. The one launch receipt reports
`observed_armed=true`, helper exit 0, start result 0, display 0, windowing mode 5,
and requested bounds **[1020,80]–[2240,1910]**. Its nonce matches the runner
argument. Expected visual rectangle **[1020,80]–[1716,1124]** and scale **0.57**
are fixture expectations, not observations of this failed window. Reconstructing
the fixture JSON reproduces `reference_sha256=24284ec4…`. Its separate
`reference_image_sha256=320bd0eb…` identifies the coordinator's manual landscape
reference image; the PNG remains phone-only and was not retrieved or inspected
for this archive.

## Failure boundary and cleanup

Independent parsing finds exactly three ordered phases:

1. `physical_artifacts_verified`
2. `physical_float_launch_armed`
3. `physical_owned_operation_failed`

There is no `physical_float_before_visible` or
`physical_actual_editor_ime_bound_visible` phase; `observations.json` is empty.
The failure is `External floating creation rejected`, caused by
`Floating content differs from selected reference 1220x1830@3 at 464dpi`.

Exact captured runner source places `verifyWindow` before
`super.callActivityOnCreate` and before visibility. Its failing branch combines
multi-window/PiP state with width, height, density and rotation matching. The
receipt gives the selected tuple, **not the actual operand values**; it cannot
identify which condition differed or establish the cause. Diagnosis remains
open, with no relaxation or fix claimed here.

The runner reports **one owned Activity**, **one rejected creation**,
`physical_owned_task_id=-1`, `physical_expected_activity_present=false`,
`physical_cleanup_complete=true`, and `physical_ime_selection_unchanged=true`.
No task number is reconstructed from the unassigned admitted-task ID. The
collector's QA-specific task inventories are empty before and after, supporting
removal of the newly created task. Full AM/WM inventories are not included;
these are point checks, not continuous task/window isolation.

All nine summary checks reproduce: JUnit success, no-failure and launch contract
are **false**; cleanup, arming, empty operator errors, restored task inventory,
production identity and listener equality are **true**. QA identity and all
five preference-file samples match across **5.699 seconds**; QA process and
service endpoint samples are empty/absent. Zero recorded focus losses does not
qualify focus continuity when no editor was reached.

## Separate attempts and limits

The [attempt-1 archive](../physical-floating-v6-ime-attempt1/README.md) preserves
the exact 229-byte stderr and collector. Line 32's strict `[8804]` inventory
assertion blocked before installation, instrumentation or launch; the coordinator
reports that task was already gone. It is not an executed JUnit or app failure.
The attempt-2 collector changes only the output directory and expected inventory
to `[]`, with no admission-rule relaxation.

The [separate manual landscape bundle](../manual-landscape-first-layout/README.md)
now retains the helper launch and exact cleanup receipts for task 8805, with a
QA-only projection and the coordinator's visual fit observation. That result
is not this instrumented run. No PNG is copied; the fixture reference hash alone
does not independently establish visual outcomes.

Both [private-v6 existing-history passes](../private-v6/README.md) remain valid
within their scopes. The older empty-history mismatch and unresolved private-v4
admission failure remain intact. This failed physical attempt supplies no
performance, active recovery, credential Apply/Start, keyboard-origin input or
new-feature acceptance. Archive work performed no build or phone action.

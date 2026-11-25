# USB 3c16 actual inactive update and floating fit

Host-only archive of the receipt evolution after preparation commit `541fae6`.
The existing [preparation packet](../20261125-spacing-usb-update-fit-prep-01/RUN.md)
is historical preparation, not the final device result. This new archive was
created in an isolated RAM worktree from `4a2e948d84773967e166be72ea59286be44a1693`.
The retained Python files are historical source evidence; do not run them or
replay any saved operation from this archive.

## Actual receipt evolution

| Step | Saved result |
| --- | --- |
| Inactive update check | `readonly_compatible`; 8/8 checks true |
| Stage | `staged`; 8/8 checks true |
| Install | `replacement_verified`; 7/7 checks true; install terminal 0 and `Success\n` |
| Normal floating fit | task 37347, activity 43256803, window 57d37c3 |
| Original Settings click 01 | `module_drift` hold before input; original evidence preserved |
| Corrected Settings click 02 | input terminal 0 |
| Lower Settings scroll 01 | scroll terminal 0 |
| Back 01 | back terminal 0; returned Home capture retained by hash |
| Close 01 | remove terminal 0; owned task closed and sampled state restored |

[Update projections](evidence/update.json) bind the exact predecessor
`b13e227f40b9fca124e17b5cf75cc3f5b07f3b436c86fde669db2827186401f4`
to candidate `3c16ae6ce82fdf32f9edabd7109ec595a19b82168e43e563530c1dae3ca2baaa`
(34,568,537 bytes). Actual source is `01be3f8e1f87b9a7668b64a2ab84df34ff406583`,
library `d3aced695a49d193f32edfb9abb21236c5147bfc`. The receipt retains QA UID
11519, observer UID 11522 and observer06 identity; production samples, caller,
device identity, IME and external-activity hash compare equal. Root's original
admission explicitly records inactive app/observer and no conflicting input,
recording or instrumentation. These are saved observations, not a fresh admission.

[Fit and closure projections](evidence/fit-and-closure.json) retain the
1000x1600 content, 421 dpi, rotation 0, display 0 and bounds
`[40,300,1040,1900]`. All derived step comparisons pass. Closure restores
Reverb task 37175, activity 49513882, window 94c2496, with the original
target, observer, focus, IME, external-activity hash, device identity and
production samples equal. The closure receipt is
`owned_task_closed_and_samples_restored`.

## Hold and exact correction

[Hold and correction evidence](evidence/hold-and-correction.json) preserves
the original click01 context/selection hashes, directory inventory and the
correction receipt's explicit `settings-click-01 module_drift; no input dispatched`
report. Click01 has no standalone failure/traceback, before-input sample or input
terminal file. Do not invent a terminal failure receipt: the failure name comes
from the retained correction receipt, corroborated by source order and the saved
directory. The original helper's driver pin is b13's `e3b19d93...`, while the
spacing driver is `6ff0bfaf...`; the module guard precedes input dispatch.

Both original and corrected helper/wrapper bytes are retained under
[sources](sources/), including the original lower01 wrapper. The original
helper and continue01 wrapper also match the committed preparation packet.
The corrected helper changes only APP and DRIVER constants; every function AST
is unchanged. Continue02 selects the new helper and unused Settings click/view02
receipt paths. Lower02 changes only the helper path/pin and still writes the
originally unused lower-scroll01 namespace. No hold was replayed or rewritten.

| Corrected source | SHA-256 |
| --- | --- |
| `fit/settings-close-spacing.py` | `5354835403d359a01dc50efb4695b29268a606ebd461de3de58c524c0f5422f0` |
| `root-spacing-continue-02.py` | `4f7548580e8ec9f67bccb7f3e9482e22aad83694fb1cc9ed3875649a286bf601` |
| `root-spacing-settings-lower-02.py` | `9fe831002edeaef25d46e37d8d9e19fa914e66fed00f8f1afbda779719c5818e` |

## Visual attribution and limits

**Root reported individually viewing Home, Settings, lower Settings and returned
Home, confirming readable floating fit, spaced Provider labels and empty
credential placeholders.** This is explicitly the root report supplied in the
task handoff. [Its separate record](evidence/root-visual-report.json) binds the
four saved image hashes. This archive lane did not view images or perform UI work.

Original preparation, producer and receipt flags are preserved, including
`phone_actions=false`, `device_actions=false`, `host_prepare_pending=true`,
runtime/production acceptance false, and machine visual, onboarding,
unobscured-fit and private-data claims false where originally recorded.
See [historical flags](evidence/historical-flags.json) and the unmodified
flag values in the fit/update projections. Historical pre-dispatch unknown
records remain historical unknown records; later saved terminals establish
completion without rewriting those records.

The archive provides public receipt projections and original-byte SHA-256
bindings, not full private UI/device dumps. No screenshots, hierarchy bodies,
transport serials, raw device/process inventories, APKs or private data are
copied. Public production/device checks are point samples, not continuous
isolation or kernel process-birth proof. No private-data preservation or
migration qualification, full100, performance, observer runtime compatibility,
or production acceptance is claimed. The later full100 work belongs to the
separate Aristotle lane and is excluded.

## Host-only verification and manifest

[source-manifest.json](source-manifest.json) identifies 68 selected existing
RD files (7,487,190 source bytes) by P/B root, relative path, size and SHA-256.
Images and private records are represented by hashes or allowlisted projections.
[manifest.json](manifest.json) hashes every archive payload file except itself;
its count and bytes are separate from the source count and bytes.

Verification is limited to JSON parsing, original-byte/hash matching, static
AST/source comparisons, saved receipt-chain and context binding checks,
scoped equality comparisons and Git whitespace/scope checks. No source helper
was imported or executed. There were no device/ADB/UI/process-control calls,
reruns, builds, runtime/deadline caps, protected-PID queries, broad process scans
or writes to the shared RD checkout. Only this new worktree's documentation
was committed; main was not changed or pushed.

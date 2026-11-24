# e4 Home fit, followed by hidden/fullscreen state

Root's visual review establishes **readable, unclipped, unobscured Home controls**
on installed QA **`f23305fa1652303d7d1855ffece459188a9dafc9c168459f54f138badf023c4e`**,
app **e4c20fb** / library **e17bec6**. The Settings button is visible; Settings,
empty editors and IME were **not tested**. This is bounded Home fit only, not a
full normal-flow, first-frame performance or production-acceptance result.

The exact public [Home receipt](home-visual-result.json) records attempt
`final-e4-visible-home-v2`, exit **0**, output drained. Root Activity **167045163**
in new task **8831** was launched by UID **0 / `com.android.shell`**. Root reports
initial **freeform, size 1**. The device had returned to portrait before
admission; current geometry was correctly used: **1220 × 1952**, density **464**,
rotation **0**, requested bounds **[0,250]–[1220,2202]**. The matched physical
frame is **[0,250]–[854,1616]**, **854 × 1366**, observed PID **17791**, UID
**10716**, with no forced scale. `focusable:true` is not a current-focus claim.

Root reports Home reached with preserved onboarding. All **12 preservation
comparisons** are collector-reported true, with no changed QA files. Their
underlying before/after snapshots are not included here. Production identity,
process and listener equality covers samples only; byte equality is not semantic
migration acceptance. **`same_apk_reinstall:true` is only the comparator's equality
label: this Home operation performed no installation.** Active recovery remains
false.

At **20:39:20.133295 UTC**, the same task and Activity are recorded **visible=false,
mode=fullscreen, size 1**, with **no matched QA InputDispatcher window**. Two
identical source task headers represent one task, not two. IME is recorded false
and recording inactive at that observation. Root reports **no click, Back,
resize, close or other owned UI action after launch**. The cause of the state
change remains unclassified; no initiating actor or mechanism is established.

Both selected and active CM semantic snapshots returned **unavailable**. Their
cause is also unclassified; this does **not establish a QA defect** or an empty
app UI. No node action was dispatched. Root preserves the hidden state without
relaunch and posted a coordination-topic message for other-owner context.
[Operator observations](operator-observations.json) retain those attributed limits.

The phone-only image is **1,579,826 bytes**, SHA-256
**`ab169303b0212d2ab0bbf6a740ab3d59b85cd18ee7ac83d292c25d7ce82e31d1`**.
Its path is in the receipt; no image bytes were viewed, copied or rehashed by
this archivist. The filename `first-window.png` is not compositor first-frame
timing evidence.

[Verification](verification.json) passes **12/12 new receipt-consistency checks**,
distinct from the twelve reported device preservation comparisons.
[Manifest](manifest.json) binds the exact receipt and authored account.
[Pending gates](PENDING_GATES.md) separates built/audited release, accepted offline
QA identity and installed-QA evidence from remaining device/acceptance work.
Original failures, earlier packets and the prior common-v8 proof are unchanged;
no historical hash sweep or phone/build action was performed.
Task/PID/UID values describe these observations, not future admission guards.

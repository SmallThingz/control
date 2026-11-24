# Retained 107 Home fit and later ownership limits

Root visually observed readable, unclipped Home controls with no overlap on QA
content in the initial normal floating launch of **task 8822**. This is bounded
Home evidence for QA **`090166fa97d7ee13b2a8c724ed3e2faa37e99625f55845d52bea5a277e09705a`**,
UID **10716**, PID **10866**, app **1070763** / library **e17bec6**. It is not
an owned fresh onboarding flow, Settings/IME/input pass or final acceptance.
The archivist did not operate the phone or view/export any image.

The [reduced transfer receipt](transfer-receipt.json) verifies all **eight**
base64 payloads against their recorded sizes/hashes and local bytes. The ninth
file, [selected-window metadata](selected-window-observation.json), matches the
envelope's derived selection. Original payload/envelope hashes remain recorded;
raw dumps, unrelated focus identity, binder pointers and base64 are excluded.

| Checkpoint | Evidence and boundary |
| --- | --- |
| Before, **19:27:37.944 UTC** | QA identity and two preference-file hashes/sizes; service absent. Only a before sample is supplied for files, production and listeners, so this packet establishes no before/after preservation for the launch |
| Admission | Rotation **0**, IME hidden, recording empty at this point; unrelated focus is fingerprinted |
| Normal probe/launch | Both exit **0**, empty stderr; probe `launched:false`, actual launch `start_result:0`, requested logical bounds **[0,250]–[1220,2202]**, mode **5**, matching nonce |
| Initial selected QA window | New task **8822**, size **1**, freeform; window **2762020**, Activity **155216186**, physical frame **[0,250]–[854,1616]**, own focus. Existing task **8821** has a separate before header and is retained |
| Root visual observation | All Home controls readable, no clipping/overlap. Root reports actual logical **1220 × 1952**, density **464**, about **0.7** physical/logical scale. These logical configuration/visual details are attributed; this selection contains the requested bounds and physical frame, not a full display configuration. InputDispatcher `globalScale=1` is a separate field |
| Root report, **19:28:40** | Unrelated focus, audio active, current selected snapshot unavailable; preserve window and defer input |
| Root report, **19:29** | Claims `released=true`; no raw release receipt supplied. This is not task removal or cleanup proof |
| Identity read, **19:30:36.932365** | Same QA package/APK/UID/PID/start ticks; task **8822** freeform, size **4**. Initial Activity remains, plus **246655731**, **162339818**, **99089524**; actor/cause unknown. Two source headers describe one task, not two tasks |

Root reports the three added Activities are new, not reparented from old task
8821. The supplied old-task record contains only its header, so that exclusion
is coordinator-attributed. No root Settings action, IME operation or UI input
after launch is established. Preserve externally changed windows; this archive
does not record cleanup or restore ownership after focus loss.

Phone-only image `final-107-visible-home-v1/first-window.png` is bound by supplied
SHA-256 **`184493718bb4f47dc26ae1cafad8b363c541e33396fe8d4039de143234ac01ad`**.
Neither this image nor the raw input/display dumps were independently rehashed
here. The filename does not establish compositor first-frame timing.

[Operator observations](operator-observations.json) separate testimony from
transferred records. [Verification](verification.json) records **12/12** new
transport/identity/launch consistency checks; [manifest](manifest.json) binds
the reduced outputs and source hashes. No older archive sweep was run.

The [earlier manual limits](../final-107-manual-1924/README.md) and
[two library ART passes](../final-107-update-headless/README.md) retain their
own scopes. Full owned onboarding, Settings fit, actual IME/input, performance,
active recovery and qualification of the next exact app freeze remain open.

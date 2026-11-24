# Final 107 update and actual CM headless regression pass

The supplied records establish the **439 → 090 QA update** and **two actual CM
headless library regression passes**. The update preserves sampled UID/files
with the service absent. The headless pass exercises real-View measurement in
the library's self-targeted test package; **it is not physical app rendering,
a permission/onboarding flow, IME, performance or active recovery acceptance**.

Later manual UI observations are recorded separately below. Their improved
onboarding appearance does not establish unobscured fit or an owned Continue
transition. The latest reported Connection setup screen has unknown attribution.

## Actual QA replacement

[Dispatch](final-107-update-v1/dispatch.json) records one
`pm install -r --user 0` of the staged final-107 QA APK.
[Install](final-107-update-v1/install.json) returns exit **0**, `Success`,
empty stderr. [Before](final-107-update-v1/before.json),
[fresh-before-install](final-107-update-v1/fresh-before-install.json) and
[after](final-107-update-v1/after.json) bind:

| Observation | Result |
| --- | --- |
| Before APK | `43960d5946cdb8fbf075b6f62ca3d0ebb3fa34d2e2a61f1dce95595416243628` |
| Installed APK | `090166fa97d7ee13b2a8c724ed3e2faa37e99625f55845d52bea5a277e09705a` |
| Source / library | `10707630765ddbe92544a5a4858d6809295f4015` / `e17bec64e38a2d4f1758f993dc1199a57b321a1a` |
| Package / UID / version | `app.smallthingz.control.uiqa.cloud` / **10716 preserved** / **36** |
| Fresh before / after, UTC | **19:06:56.035 / 19:07:00.352**, 2026-11-24 |
| Sampled QA files | **One preserved**, `de/shared_prefs/control.background.xml`, 134 bytes, same SHA-256/owner |
| QA process endpoints | **25334 / start 46590478 → 10866 / start 46856542** |
| QA service | Absent at all three samples |
| Production/process/listeners | Equal at all three samples |

The fresh-before/after interval is **4,317 ms**. These comparisons reproduce
from the retrieved originals. Non-QA rows are retained publicly as canonical
fingerprints. Process change plus service absence is **not active transport
recovery**. This bounded replacement does not restore data continuity with the
earlier removed UID-10709 installation or transfer its functional passes.

The [public preflight projection](final-107-update-v1/preflight.json) retains
QA identity/service/file count and hashed context only. **The original
collector overscoped its task block and included other-app metadata. All raw
task rows are omitted, including the apparent QA block.** Original size/hash
and task-block fingerprint remain bound; complete originals stay local/phone.
This minimization does not claim the original capture was appropriately scoped.

The [prior signing packet](../final-107-qa-signing/README.md) remains immutable:
its `installed:false` was its earlier checkpoint. This new packet supplies the
subsequent actual update; no old receipt is rewritten.

## Library test install and exact target

[Library dispatch](library-e17-install-v1/dispatch.json) and
[install result](library-e17-install-v1/install.json) record exit **0**, `Success`.
[Installed identity](library-e17-install-v1/after.json) binds:

- APK **`be3acbba8be12487520c9a0fe8d47f7ef906ab0d90f385512c33f15e3d67e8c0`**,
  **16,062,877 bytes**, test UID **10719**.
- Package and instrumentation target **`smallthingz.ui.test`**;
  component `smallthingz.ui.test/androidx.test.runner.AndroidJUnitRunner`.
- [Manifest](library-manifest.txt) records that self-targeted runner and a
  debuggable library test package. It does not target the Control QA Activity.
- [Signature output](library-signature.txt) reports one signer, **v2 verified**,
  certificate **`8f5ae8eba6876572b86c6838f395e74402e1b79d1ff2fbef4cc279fa28455825`**.
  This differs from Control QA's `52e99e…` signer, consistently with separate
  self-instrumentation.

QA/production/listener samples are equal across the library installation.
These are captured metadata/signature outputs; the archivist did not install,
rehash the library APK, rerun the signer or collect a duplicate build packet.

## Actual ART execution: two passes, bounded scope

[Request](onboarding-e17-art-01/request.json) and
[dispatch](onboarding-e17-art-01/dispatch.json) select the whole
`smallthingz.ui.components.ReverbPermissionOnboardingLayoutIntegrationTest`
class, analytics disabled, with the exact self-targeted runner.
Test identity is equal in [before](onboarding-e17-art-01/test-before.json),
[admission](onboarding-e17-art-01/test-admission.json) and
[after](onboarding-e17-art-01/test-after.json).

The exact [stdout](onboarding-e17-art-01/stdout.txt) is **1,665 bytes**,
SHA-256 **`18f6c3424d852f1565a3731ae0566eab856315bf885d8e2abc6019d80e2737e1`**.
Both named methods have start/status **1** followed by success/status **0**:

- `permissionContentRemainsVisibleAcrossContinueStatesAndQualifiedHeights`
- `enlargedTextKeepsAVisibleScrollablePageAndIntrinsicFooter`

It reports **Time: 0.418**, exactly one **`OK (2 tests)`**, terminal code **-1**,
and no failure marker. [Stderr](onboarding-e17-art-01/stderr.txt) is empty.
[Exit receipt](onboarding-e17-art-01/exit.json) records known exit **0** and
complete streams. [Operator driver exit](onboarding-e17-art-01-operator/exit.json)
is also **0**, with empty [driver stderr](onboarding-e17-art-01-operator/driver-stderr.txt).
The dispatch's initial `unknown_until_exit_receipt` remains unmodified alongside
this later completion.

[Summary](onboarding-e17-art-01/summary.json) and
[operator stdout](onboarding-e17-art-01-operator/driver-stdout.txt) explicitly
retain **`physical_render_qualified:false`**, no retry, and no established
continuous isolation/causal attribution. The 0.418 s JUnit duration is not an
application performance measurement. Source labels in the request are operator
bindings, not proof recovered from DEX; completed build provenance is separately
being collected by Halley.

QA identity/process (new090, UID **10716**), production and listener comparisons
reproduce from [public before](onboarding-e17-art-01/public-before.json) and
[public after](onboarding-e17-art-01/public-after.json). The independent
[window before](onboarding-e17-art-01-operator/windows-before.json) and
[window after](onboarding-e17-art-01-operator/windows-after.json) records have
empty **test** Activity/window arrays and equal foreground-focus fingerprints.
These endpoints do not exclude a transient window/focus change; no continuous
isolation or broad no-Activity-ever claim is made.

## Separate manual UI checkpoints: improvement with unresolved limits

[Manual checkpoint](manual-ui-checkpoint.json) is attributed to root's reports;
its raw launch/window/lease receipts are **not** part of these 27 retrieved files.

Initially root reports task **8821**, UID **10716**, PID **10866**, freeform
**1220 × 1952 / 464 dpi / rotation 0**, displaying **all three permission rows
and a small Continue control**. This improved view no longer shows the earlier
oversized Continue-only appearance. The image prefix reported is `d4b3a…`;
no complete receipt/hash is supplied here. **PiP overlaps the right side of
Notifications, and the QA window is unfocused.** No unobscured fit or completed
fresh flow follows. The first focus attempt expired its lease at the first
assertion **before input**; no tap occurred.

At **19:16:27 UTC**, root's read-only geometry/image review reports the **same**
task/UID/PID still freeform, externally shrunk and moved right, now showing
**Connection setup**. Root **did not click Continue**; the screen transition's
actor/cause is unknown. Image SHA-256:
`2ed55a108c155d437e1f462aa9c2634e5eefb0c9cdfbfce7e5fe3cdccadb46f6`.
All images remain phone-only and were neither viewed nor exported by the
archivist. The input-window filter returned empty because it expected the wrong
line format; **that result does not establish window absence**.

Root reports no further QA input, preserves the window and defers input during
apparent active phone use with pop-up focus/dictation. Background proof/release
work continues separately. An owned Continue transition, full fresh flow,
physical IME, performance, active recovery and production readiness remain
unestablished. The [original 439 failure](../final-673-new-install-onboarding/README.md)
stays preserved; the library ART pass does not retroactively erase it.

## Archive integrity and privacy

[Verification](verification.json) binds all **27** supplied runtime records to
the independently decoded **4,885-byte** archive, SHA-256
`c1fba95ca6248039f1b79df01c1888868291e82b705ef5cb6c4980de2f6173e2`.
Every member matches its local original. The raw archive itself is **not**
committed because it contains the overscoped preflight.

[Manifest](manifest.json) distinguishes byte-exact public records from **10
minimized projections**, plus the separate public library manifest/signature
and authored verification/manual account. Raw other-app task/focus metadata,
boot identifiers and non-QA process/listener rows are omitted or fingerprinted.
No APK, image, credential or source secret is committed. Originals remain at
`/workspace/control/.tmp/control-final-107/runtime-evidence` and on the phone.
This review performed no phone action, build, test rerun, duplicate build-proof
collection or historical hash sweep.

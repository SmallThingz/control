# Android 16 real-IME feasibility for the owned QA display

Source review, 2026-11-24. **Real IME qualification is not supported by the
current protected private-display contract on the reviewed AOSP builds.**
The decisive restriction is top-focus admission, not just keyboard placement.
Setting the owned display to `DISPLAY_IME_POLICY_LOCAL` does not override it.
This document proposes future work only: no device commands, setting changes,
builds, input, installations, harness changes or new acceptance flags were made.

The current fixtures deliberately combine `ALT_FOCUSABLE_IM` with hidden soft
input before Activity/window admission. For a focusable window,
`ALT_FOCUSABLE_IM` excludes interaction with the IME. Removing the hidden state
alone does not undo that exclusion. Existing assertions therefore do not verify
real keyboard binding, composition, keyboard actions, or TalkBack. Normal
minified-app flows have not yet passed; root is resolving startup tracing.
See the [current local contract](README.md) and AOSP
[window IME eligibility](https://android.googlesource.com/platform/frameworks/base/+/99b01a65cc4c104933788b3143285ab6bae65827/core/java/android/view/WindowManager.java#2973).

The sources below are pinned, not floating documentation claims. The inspected
`frameworks/base` branch heads resolved to:

| Source | Immutable revision | Relevant admission check |
| --- | --- | --- |
| `android16-release` | `99b01a65cc4c104933788b3143285ab6bae65827` | [WMS `hasInputMethodClientFocus`, line 8223](https://android.googlesource.com/platform/frameworks/base/+/99b01a65cc4c104933788b3143285ab6bae65827/services/core/java/com/android/server/wm/WindowManagerService.java#8223) |
| `android16-qpr1-release` | `33b96ce8a122757002e5040ac59824bd7a262e00` | [Same check, line 8383](https://android.googlesource.com/platform/frameworks/base/+/33b96ce8a122757002e5040ac59824bd7a262e00/services/core/java/com/android/server/wm/WindowManagerService.java#8383) |
| `android16-qpr2-release` | `45034f0663f960d9ee5fb0a101a4732b71f6e2f4` | [Same check, line 8610](https://android.googlesource.com/platform/frameworks/base/+/45034f0663f960d9ee5fb0a101a4732b71f6e2f4/services/core/java/com/android/server/wm/WindowManagerService.java#8610) |

These are source constraints, not identification of the phone's vendor fork or
runtime flags. No additional phone inspection was performed. An OEM deviation
would require its own qualification; it would not supply an isolation guarantee.

**Policy and API findings.** On a non-default display with no configured
override, `DisplayWindowSettings.getImePolicyLocked` returns fallback. Display 0
returns local. `DisplayContent.getImePolicy` forces fallback for an untrusted
display; the desktop-mode override applies to a public secondary display, not
our private fixture. Trust and own focus alone do not select local IME. See
[default policy](https://android.googlesource.com/platform/frameworks/base/+/99b01a65cc4c104933788b3143285ab6bae65827/services/core/java/com/android/server/wm/DisplayWindowSettings.java#336)
and [effective policy](https://android.googlesource.com/platform/frameworks/base/+/99b01a65cc4c104933788b3143285ab6bae65827/services/core/java/com/android/server/wm/DisplayContent.java#4310).

| Platform facility | Exact supported meaning and constraint |
| --- | --- |
| `DISPLAY_IME_POLICY_LOCAL = 0` | Select the requesting display for IME placement, if input admission succeeds. |
| `DISPLAY_IME_POLICY_FALLBACK_DISPLAY = 1` | Select the fallback display; the ordinary current-user path uses display 0. |
| `DISPLAY_IME_POLICY_HIDE = 2` | Suppress IME connection/use on this display; it cannot qualify a real keyboard. It is not a promise that sending requests leaves all shared IME state untouched. |
| `WindowManager.setDisplayImePolicy(int displayId, int policy)` / `getDisplayImePolicy(int displayId)` | Hidden `@TestApi` methods, not ordinary public application SDK methods. Constants are `@SystemApi`. Both service operations require `INTERNAL_SYSTEM_WINDOW`; setting also rejects an untrusted display. Ownership alone is insufficient. |

Sources: [policy constants](https://android.googlesource.com/platform/frameworks/base/+/99b01a65cc4c104933788b3143285ab6bae65827/core/java/android/view/WindowManager.java#707),
[hidden setter/getter signatures](https://android.googlesource.com/platform/frameworks/base/+/99b01a65cc4c104933788b3143285ab6bae65827/core/java/android/view/WindowManager.java#1875),
[service enforcement](https://android.googlesource.com/platform/frameworks/base/+/99b01a65cc4c104933788b3143285ab6bae65827/services/core/java/com/android/server/wm/WindowManagerService.java#7731),
and [placement decision](https://android.googlesource.com/platform/frameworks/base/+/99b01a65cc4c104933788b3143285ab6bae65827/services/core/java/com/android/server/inputmethod/InputMethodManagerService.java#2375).

There is no IME-policy subcommand in the reviewed AOSP
[`WindowManagerShellCommand`](https://android.googlesource.com/platform/frameworks/base/+/99b01a65cc4c104933788b3143285ab6bae65827/services/core/java/com/android/server/wm/WindowManagerShellCommand.java#95).
Do not invent `wm set-ime-policy` or use guessed Binder transaction numbers.
A future platform-test helper could use the typed API with narrowly adopted
`INTERNAL_SYSTEM_WINDOW`: AOSP
[Shell requests that permission](https://android.googlesource.com/platform/frameworks/base/+/99b01a65cc4c104933788b3143285ab6bae65827/packages/Shell/AndroidManifest.xml#175),
and [`UiAutomation.adoptShellPermissionIdentity(String...)`](https://android.googlesource.com/platform/frameworks/base/+/99b01a65cc4c104933788b3143285ab6bae65827/core/java/android/app/UiAutomation.java#598)
supports a permission subset. Permission adoption does not expose hidden SDK
members or establish OEM API availability. A separately reviewed platform test
build/typed bridge is required; the present harness has neither permission nor
this API path. No persistent grant, blanket shell identity, hidden-API policy
change, or global `wm reset` belongs in that proposal. Read back the effective
policy: the [framework wrapper](https://android.googlesource.com/platform/frameworks/base/+/99b01a65cc4c104933788b3143285ab6bae65827/core/java/android/view/WindowManagerImpl.java#310)
swallows `RemoteException`, so a returned setter call is not success evidence.

The setter accepts a numeric ID, **not a unique-display capability**. Any future
helper must derive that ID from its still-held `VirtualDisplay`, serialize policy
operations against its own close path, reject display 0, and check validity,
unique identity/name, owner UID/package and required flags immediately before
and after the call. A stopped/lost handle invalidates subsequent operations.
There is no atomic expected-unique-ID argument: these checks cannot eliminate
an external removal/recycling race. Never retry or restore against a remembered
ID after losing ownership. This is an API limitation, not a reason to broaden
cleanup permissions.

For virtual displays, the reviewed settings provider keys entries by unique ID,
keeps overrides in memory rather than writing them to disk, and removes tracked
virtual entries on display removal. A future orderly cleanup may restore only
the captured policy on the still-verified owned display before releasing its
handle; after removal, verify disappearance without mutating the numeric ID.
Do not edit display-settings files or restore anything on display 0. See
[`DisplayWindowSettingsProvider`](https://android.googlesource.com/platform/frameworks/base/+/99b01a65cc4c104933788b3143285ab6bae65827/services/core/java/com/android/server/wm/DisplayWindowSettingsProvider.java#274).

**Why local placement does not solve focus or concurrent input.**
`OWN_FOCUS` gives the trusted display its own focused window and touch mode.
`STEAL_TOP_FOCUS_DISABLED` keeps it from taking top display focus. AOSP explicitly
documents that this latter flag also prevents showing an IME because IME support
is restricted to the top-focused display. The WMS checks in all three revisions
above enforce equality between the client's display and the top-focused display
before accepting IME focus. Thus a private editor can have window focus and pass
local click tests while its real-IME request is rejected. See
[display flag contract](https://android.googlesource.com/platform/frameworks/base/+/99b01a65cc4c104933788b3143285ab6bae65827/core/java/android/view/Display.java#356)
and the [unchanged QPR2 limitation](https://android.googlesource.com/platform/frameworks/base/+/45034f0663f960d9ee5fb0a101a4732b71f6e2f4/core/java/android/view/Display.java#357).

If a request is admitted, IMMS selects the display and switches the current
client: it deactivates/unbinds the previous client and replaces the input
connection, editor state and binding sequence. Moving the IME to another display
can unbind/rebind the method and replace its window token. Those operations can
interrupt a primary editor even when rendering is entirely local. See
[client switch and connection replacement](https://android.googlesource.com/platform/frameworks/base/+/99b01a65cc4c104933788b3143285ab6bae65827/services/core/java/com/android/server/inputmethod/InputMethodManagerService.java#2110),
[old-client deactivation](https://android.googlesource.com/platform/frameworks/base/+/99b01a65cc4c104933788b3143285ab6bae65827/services/core/java/com/android/server/inputmethod/InputMethodManagerService.java#1857),
and [IME token removal/recreation](https://android.googlesource.com/platform/frameworks/base/+/99b01a65cc4c104933788b3143285ab6bae65827/services/core/java/com/android/server/inputmethod/InputMethodBindingController.java#494).

Android 16's `concurrentInputMethods` is not a same-user per-display isolation
switch. Enabling concurrent multi-user mode also requires Automotive, visible
background users and the global per-display-focus resource; the method documents
profile incompatibility. QPR2 retains these gates. The binding controller and
current client live in `UserData`, indexed by user, not an independent QA display.
Our own-focus creation flag does not satisfy the global resource requirement.
Another package, virtual display, work profile, or custom-IME selection is not
proof of a second isolated current-client slot. See
[concurrency gate](https://android.googlesource.com/platform/frameworks/base/+/45034f0663f960d9ee5fb0a101a4732b71f6e2f4/services/core/java/com/android/server/inputmethod/InputMethodManagerService.java#311)
and [per-user state](https://android.googlesource.com/platform/frameworks/base/+/99b01a65cc4c104933788b3143285ab6bae65827/services/core/java/com/android/server/inputmethod/UserData.java#38).

Primary-user state that can change despite local rendering includes the current
client UID/PID/display, active-client status, input-connection identity, focused
editor/window binding, session sequence, IME token/display, shown state and
requested visibility. Composition/candidate UI can be interrupted by the
connection change without collecting its contents. The primary top-focused
window remaining unchanged, or `mInputShown` returning to false, cannot rule this
out. [`InputMethodBindingController`](https://android.googlesource.com/platform/frameworks/base/+/99b01a65cc4c104933788b3143285ab6bae65827/services/core/java/com/android/server/inputmethod/InputMethodBindingController.java#77)
and [`ImeVisibilityStateComputer`](https://android.googlesource.com/platform/frameworks/base/+/99b01a65cc4c104933788b3143285ab6bae65827/services/core/java/com/android/server/inputmethod/ImeVisibilityStateComputer.java#117)
track these separately. Finishing/removing the current QA client can itself hide
the shared IME; an owned window token bounds the caller's request, not all effects
on shared service state. See [client-removal handling](https://android.googlesource.com/platform/frameworks/base/+/99b01a65cc4c104933788b3143285ab6bae65827/services/core/java/com/android/server/inputmethod/InputMethodManagerService.java#1823).

Three concrete counterexamples bound the claim:

- Keep both display focus flags, select local policy, and make the QA window IME
  eligible: WMS can reject it because display 0 is still top focused. Local layout
  and field focus are not real-keyboard evidence.
- Remove the no-top-focus-steal flag and admit the QA editor with local policy:
  keyboard placement can be correct while the primary user's old client is
  deactivated. This violates the protected private-display contract even if the
  keyboard never paints on display 0.
- Observe identical before/after primary state after a short QA connection:
  a transient client switch/rebind can have occurred between snapshots. A later
  unrelated primary SHOW or restored endpoint does not make that interruption
  exogenous. Existing mixed `mFocusedWindow` rows and missing IME-target fields
  remain unproven; this review does not retroactively qualify archived receipts.

**Next viable route: an owned foreground session on the actual physical phone.**
Emulators are forbidden. The user explicitly authorizes CM testing; root should
use the actual CM backend under current ownership coordination. No renewed user
confirmation is required for this authorized foreground work. Presume the phone
inactive unless fresh, direct evidence shows actual human, automation or recording
activity. Stale focus, PIDs or reservations alone do not block testing. Fresh
conflicting activity requires coordination through root, not an invented blanket
requirement for a dedicated device or an idle-phone confirmation.

The private-display source conclusion remains unchanged. Foreground testing is
a separate execution path: keep the protected harness's flags, admission rules
and IME exclusion intact. Do not remove its no-top-focus-steal flag, change its
IME policy, or relabel a foreground result as private-display isolation evidence.

1. Root checks current ownership and fresh activity, then opens the audited
   `app.smallthingz.control.uiqa.cloud` app in the physical phone's foreground on
   display 0. Use synthetic owned fields with the already enabled real keyboard;
   no custom IME installation, primary setting changes or unrelated app actions.
2. Exercise one bounded show/edit/selection/action/hide case through actual CM
   keyboard interaction. Direct set-text, paste or node actions alone do not
   qualify IME composition or action-key delivery. Keep synthetic values local;
   report observed callback/selection outcomes without field contents. Foreground
   focus and IME-client changes are expected and must be attributed to this QA
   session, not called exogenous or evidence of concurrent isolation.
3. Bound the initial case to 30 seconds with an independent 60-second timeout.
   Stop targeted input if fresh conflicting activity appears or ownership of the
   foreground target is lost. Finish only owned QA Activities and clean up only
   exact QA artifacts through root; do not kill the IME, reset another package,
   or manipulate unrelated windows to manufacture restored state.

For a separate routing/isolation claim, evidence would include user-qualified
numeric client/display IDs, top-focus
display, section-qualified opaque window/token identities, binding sequence and
IME token display (`mCurTokenDisplayId` / `mDisplayIdToShowIme`), visibility bits,
own editor connection callbacks, and correlated start/show/hide uptime events.
The current reducer does not collect all of these. That limits routing/isolation
claims; it does not block the authorized foreground session. Any later collector
extension must preserve fixed-key minimization and bounded output.
No external package/component/title, editor contents, predictions, clipboard,
keyboard pixels or broad traces are needed. Missing sections, history gaps and
unplaced events must remain explicit. Own-window IME insets plus accepted binding
and IME visibility metadata can qualify show/hide behavior; an `InputConnection`
creation callback or successful `show()` invocation alone cannot. This is still
not proof of real keystrokes, composition, selection, action delivery or TalkBack.

The foreground route requires no virtual-display allocation or display-policy
mutation. Existing private-display runs retain their exact-handle cleanup contract.
Full composition and action-key qualification can proceed in the authorized CM
foreground session once the app starts successfully. TalkBack remains a separate
accessibility exercise; node actions do not substitute for it. Automotive
concurrent-user infrastructure is not needed for this foreground route. Until
actual evidence exists, retain the real-IME/accessibility limitations. Neither
this correction nor a proposed run establishes production readiness or changes
the archived isolation outcomes.

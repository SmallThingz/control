# Browser draft and completed-consent retention review

Base: `2b5f81118701c0aa142c912fab0a533736301e64`.
Shared UI: `a7a746365a64c86733062ce59218cd3c56e9619b` (unchanged).

The bounded council reviewed browser address/chrome, tab lifetime, appearance,
integration consent, credential controls, permissions/onboarding, process
accounting, and physical qualification options. It found two app defects:

* Closing a tab discarded its unsubmitted address draft and selection. Undo now
  retains that tab's immutable address snapshot and restores it through the
  existing editor restoration path. Closing an active tab outside the overview
  first captures its current editor. No navigation or new UI is introduced.
* A completed integration approval left its deadline callback queued, retaining
  the presentation until expiry. Callbacks now have a per-consent Handler token.
  Completion removes obsolete callbacks; completed offscreen holds remain until
  matching host resume or expiry. Pending approvals and other tokens are retained.

Independent source reviews accepted both changes. A proposed permission-card
spacing change was rejected: the existing concatenated warning group follows the
shared Reverb component, and extra rounded groups/gaps had no demonstrated defect.

## Focused checks

The six `ClosedBrowserTabTest` tests passed. They cover exact draft text and
selection, untouched display URLs, deliberately empty drafts, replacement/clear,
and the existing one-use close-history behavior.

The same seven deterministic timer tests compiled against both production method
slices. The parent had four assertion failures concerning retained callbacks;
the candidate passed all seven. The generic timer queue holds the actual
extracted production lambdas. Pending deadlines, matching/different host resume,
duplicate completion, and token isolation remain covered. See
`tools/qa/integration-timer` for reproducible extraction and explicit boundaries.

The native claimed-history test had a separate fixture error: 140 simultaneous
process reservations exceeded the unchanged output-memory budget before reaching
its intended assertions. The correction seeds 140 claimed nonprocess receipts
explicitly and exercises four starts plus a cancelled spare. It does not change
production quotas, polling behavior, or claim that ordinary nonprocess requests
are concurrently dispatched. The original executable failed with process capacity
reached. A fresh offline compilation of the corrected crate passed the exact test
(1 passed, 0 failed, 0 ignored). Both outputs are retained in `host-results.json`.

## Qualification boundaries

These JVM checks are not Android Handler, Activity collection, keyboard/IME,
physical Close/Undo, or PSS measurements. No new camera, microphone, file picker,
passkey, DRM, OAuth, or installed-device acceptance is claimed by this council.
The previous installed release and its failed/passed evidence remain preserved.
The shared tab-component accessibility fix remains with its existing maintainer;
it is not silently replaced or represented as included here.

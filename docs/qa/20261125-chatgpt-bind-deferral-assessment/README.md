# Initial ChatGPT bind: source assessment only

The intermediate draft-model operations do not require an editor bind. A narrow
**no-retained-draft** deferral is a candidate for later focused validation, not a
cleared implementation. No production change, test run, build or device action
is included. The b4 ordinary-navigation comparison remains first.

## Correction to d796ee64

The earlier analysis incorrectly said the final render rebinds only ChatGPT.
`renderTunnelSettings()` directly binds ChatGPT at PhoneActivity.kt:1537, then
calls `renderClientToken()` at 1538. That helper, at 607–608, calls
`bindTunnelCredentials(CLOUDFLARE)`. Thus the final render rebinds **both**
providers. The six relevant method bodies are byte-identical between sampled
e990 and b4d1fae. The old analysis/raw numbers/manifest remain immutable; this
addendum supersedes its Cloudflare-not-rebound assertion, including the rationale
in summary.json's next_action. It does not change the sampled wall intervals or
turn them into per-provider timings. `bindTunnelCredentials` takes a provider
argument that the ART method samples do not reveal.

The whole-loop deletion remains unjustified because the intermediate editor
updates have stateful effects, not because Cloudflare lacks a later bind.

## What reconciliation actually reads

In `readTunnelInputs()` (1256–1286), successful storage read completion first
restores saved model values and binds each provider (1279). It then selects a
retained provider (1280), restores retained credential values (1281–1282), and
renders (1285). The foreground/screen/revision guard precedes all of this.

`PhoneTunnelCredentialValues.restore()` (PhoneSettingsConnectionSections.kt:72–75)
updates its private string map. `TunnelSettingsDraft.select()` (12–16) updates
only the pending provider. `hasTunnelEdits()` reads saved values and that model,
not EditText contents. `PhoneTunnelDraftRestoration.reconcile()` (108–110)
returns/clears the retained model. No app-model dependency on the initial
ChatGPT editor bind was found in these operations. CredentialFieldGroup also
suppresses its edit callback while binding (218–223, 279–280).

## Why retained drafts must keep the current path

CredentialFieldGroup.bindField() (310–315) preserves selection by clamping it to
the text length after each replacement. Source-derived example, not an executed
Android fixture: an editor at selection 8 with ten characters, saved text of
length 2, then a retained draft of length 10 ends at selection 2 with two binds;
one deferred bind can leave selection 8. This demonstrates that equal final
model text does not establish equal widget state. Reachability of this exact
starting editor state was not established here; it must not be dismissed by a
model-only equality test. IME composition, masking, action cancellation and
accessibility notifications also require explicit consideration.

## Smallest prospective change, after the comparison

Only inside the successful-read loop at 1279, when `retained == null`, restore
ChatGPT's model values at the same point but defer its presentation bind to the
existing final render. Preserve Cloudflare's original restore-plus-bind, all
model restoration order, the final render, and the shared `restoreTunnelInputs`
helper and its other callers. Leave every retained-draft path unchanged.

This avoids an asynchronous deferral, cross-render cache, new library API, or
coalescing of unrelated callbacks. It intentionally removes an intermediate
bind and its live getters, widget updates and possible exceptions. Therefore
`retained == null` alone is **not** universal equivalence proof, especially if
an intervening operation throws or synchronously reenters application code.

Before any implementation clearance, focused actual-method controls must cover:

- No-retained successful reads: empty/nonempty values, selected provider and
  validation provider, final editor/action state, masking, focus, selection and
  composition; same model restore ordering and one fewer ChatGPT bind only.
- Every retained-draft path remains unchanged, including saved-shorter-than-
  retained text and provider switches; Cloudflare binding stays in place.
- Stale revision, failed read, leaving Settings, pause and closed ownership keep
  the existing rejection behavior. Intervening failure/reentrant behavior is
  either preserved or explicitly ruled out by a justified contract.

There are no candidate controls or speedup claims yet. The source assessment
does not authorize a patch ahead of b4 measurement.

Exact source/method hashes are in [source-bindings.json](source-bindings.json).
CredentialFieldGroup SHA b975a665 matches both the read a0 file and b4's pinned
d3 source inventory. No profiler/trace query or prior suite was rerun.

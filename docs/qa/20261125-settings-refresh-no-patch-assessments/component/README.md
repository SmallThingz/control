# NativeLabeledTextField delivered-state refresh assessment

**No production patch.** The fresh component-local analysis does not establish a safe useful early return. This is an isolated direct child of NativeUI40b5aaf710af213eee30a5b2da619ee18d1e5da7; frozen source and all app/candidate artifacts remain unchanged. It does not repeat the prior app restoration-loop experiment.

The apparent duplicate enabled assignment is already guarded at its actual framework destination: upstream Android16-qpr2 TextView.setEnabled returns when requested and delivered enabled state match, before its IME and cursor work. View.setEnabled has the same guard before drawable/input/accessibility effects. NativeTextField does not override setEnabled. A new caller guard would mostly duplicate these checks while potentially bypassing supplied subclass behavior.

The component's final updateVisualState is not equivalent to just that enabled assignment:

- It reads live editor focus, text emptiness and effective parent/child enablement. Paint already requires changed focus/effective enablement; label motion already requires a changed target.
- updatePlaceholder has a delivered motion predicate. When a same-target placeholder transition is still running, animate=false deliberately closes its driver and snaps opacity/visibility. The explicit refresh after childDrawableStateChanged uses animate=false, whereas the child callback uses animate=true. Dropping the second call based solely on enabled or focus equality would alter this behavior.
- Accessibility rebinding validates current ownership and compares actual stored metadata before notifying. Detach explicitly releases that metadata. Caching the last request outside that owner would not prove delivered metadata remains installed.
- setEditorEnabled always records intent independently of parent disablement. Returning because an already-disabled child equals the effective target can lose a request needed on parent reenable. Conversely, equality of previous requested values cannot detect a public retained editor's out-of-band enabled change.

These are **source-derived conditions, not newly executed regressions or phone findings**. The exact predicates and file hashes are in [assessment.json](assessment.json). The existing real-View credential and standalone-control test sources were inspected but not compiled or run. No generic host doubles, new test framework, profile or device action was introduced to turn these observations into a false runtime claim.

A narrower allocation-only change could avoid constructing equivalent supplemental accessibility metadata; it would not bypass the sampled enabled/paint path. No measured need or parent-failing meaningful regression was established for such bookkeeping, so it is not stacked as a performance fix.

The supported outcome is bounded unsupported: no concrete patch, no parent-failing regression claim, no Android/build/runtime qualification and no performance improvement claim. The c73/40b5 build and all prior artifacts remain independent.

Primary framework reads: [TextView](https://android.googlesource.com/platform/frameworks/base/+/refs/heads/android16-qpr2-release/core/java/android/widget/TextView.java), [View](https://android.googlesource.com/platform/frameworks/base/+/refs/heads/android16-qpr2-release/core/java/android/view/View.java). Exact retrieved full-file and excerpt hashes/line offsets are retained in assessment.json; excerpts remain in owned RAM .tmp/aosp. Upstream source is not an assertion about the OEM binary.

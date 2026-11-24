# ad9 endpoint reporting review

Original receipts and the manifest archived in `25dd04f` are unchanged. This is
an offline source/metadata review, not a new capture or an isolation acceptance.
The modal receipt reports 10 passing assertions; the permission receipt reports
3. Passing assertions remain distinct from IME/focus isolation qualification.

Both before/after pairs retain one recognized display-0 client, one current-focus
window, and `input_shown: [false]`. Client UID changes from 10349 to 10605; its PID
also changes. The current-focus window identity changes. No external package,
component, window title or editor content is needed to establish these facts.

The former reducer compared only `mCurFocusedWindow`, `mImeInputTarget`,
`mImeLayeringTarget`, and `mImeControlTarget` for its target-change boolean. None
of these keys occurs in either pair's retained endpoint state. It did not compare
the current client or `mCurrentFocus`, and did not expose the missing target
comparison. Consequently `target_change_observed: false` was an empty observation,
not evidence of stable primary state. `attribution: unattributed` remains correct.

With the added endpoint-only comparison, each pair produces:

```json
{
  "endpoint_state_change_observed": true,
  "target_comparison_complete": false,
  "state_comparison": {
    "primary_client": "changed",
    "current_focus": "changed",
    "input_shown": "unchanged",
    "ime_targets": {
      "mCurFocusedWindow": "unproven",
      "mImeInputTarget": "unproven",
      "mImeLayeringTarget": "unproven",
      "mImeControlTarget": "unproven"
    }
  }
}
```

The original histories retain zero show/hide events inside each probe interval,
and respectively four and one start-input events with known uptimes inside the
modal and permission intervals. Their parsed QA-relation summaries are empty.
This does not identify the endpoint change's cause: start-input routing details
were aggregated, the tracker rows are wall-time-only, and each after snapshot's
tracker summary reports 100 unrecognized window values across 100 records. Overlap of history watermarks
does not repair those attribution limits. Absence of parsed QA relations is not
proof of absence of QA involvement.

Minimum future diagnostics are the fixed endpoint comparison statuses plus
target-comparison coverage. Existing collection may retain recognized numeric
client IDs, display IDs, opaque window tokens and exact QA-membership bits.
If target attribution is needed, root must ensure the transient producer includes
recognizable current IME-target metadata; these archives cannot tell whether its
absence originated in collection or unsupported formatting. No raw names/content,
new broad dump, idle-phone assumption or acceptance override is required by this
reporting fix. `allowed_exogenous` stays false and `isolation_acceptance` stays
`not_established`. Later no-launch observations cannot retroactively establish
the cause or timing of either earlier transition.

# Actual F1 normal floating fit — USB

Root observed Home and Settings, including the lower Settings view after normal
scroll, on exact **e047 / fa370c / a0e6cc** with observer **9b / adff**.
The [unchanged root fit receipt](receipts/f1-root-admission-01/fit.json) has SHA256
`6994e9a387edd6a55df3c27446dfcc4991713f1ce797d5f11668ed05bf895261`.
This packet does not qualify prospective bd555 or observer06fc.

The owned task was **37203**, QA UID11519, observer UID11522. Both logical and
observed physical bounds were **[40,300,1040,1900]**, content1000×1600,
density421, rotation0, display0. Root reported readable Home and Settings,
empty unused Tunnel ID/Runtime key hints, disabled Apply, and unchecked Request
notifications. Home/onboarding completion and the earlier normal notification
Allow were preserved; no new permission-grant claim is made here. No credentials
were entered, and no Home Start/provider workflow was performed.

These are root's actual visual/XML observations, not a visual review performed
by the archivist. The [reduced Settings evidence](settings-semantics-reduced.json)
checks the existing QA-only semantic extraction for two enabled hint editors,
disabled Apply and unchecked Request notifications. Hint text alone is not
used to prove that credentials are absent.

The initial structural [owned receipt](receipts/f1-normal-fit-01/owned.json) and
[view receipt](receipts/f1-settings-view-01/view.json) retain their original false
onboarding/fit/review flags. The later root fit receipt is separate evidence;
those earlier files were not normalized or transplanted into a pass.

Root normally closed only task37203. [Removal terminated0](receipts/f1-owned-close-01/remove.terminal.json),
and the helper then wrote [owned_task_closed_and_samples_restored](receipts/f1-owned-close-01/closed.json).
The [reduced closure comparison](closure-reduced.json) confirms unchanged exact
app/observer identity, incoming ZFM focus, selected IME and external Activity
identity hash. The exact helper requires its public sample comparisons before
writing closed.json. These are bounded samples, not continuous isolation or
private-data preservation claims.

Original limitations remain in [retained-limitations.json](retained-limitations.json).
V3 held with `post_qa_input_window_multiple`; v4 source `a8f2078b…` narrowly
recognized the observed non-channel UID1000 system sink and reconciled the same
task. The original hold remains evidence. The first `/dev/tty` hierarchy request
returned33 acknowledgement bytes, not XML. The later unique normal dump returned
27862 actual XML bytes; root reviewed that XML and its PNG. Neither XML nor PNG
is exported here, and no foreign UI content is included.

[evidence-index.json](evidence-index.json) retains exact private artifact paths,
sizes and hashes, with ten byte-preserved small public receipts. Screenshots and
XML remain private on RD. The archivist made no device calls, helper execution,
UI actions or workload reruns. Performance, provider admission/edge execution,
active recovery and production readiness remain open. The separate full workload
was running when this packet was requested; its result is not claimed here.

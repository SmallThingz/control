# Exact USB lookup-observer profile

`usb-v4-lookup-observer-profile.json` binds signed observer9b, sourceadff, audit3a8
and new accepted two-app proofab0 to v4 1000x1600/421dpi/rotation0/display0.
Observer build targete4/e17 and appf233 are separate from observer sourceadff.

Original profile20da and a78/dd308 remain unchanged. The profile checker accepts
either complete exact profile, then requires every supplied receipt to identify
that profile's observer APK. Mixed fields and cross-profile receipts are rejected.
This does not replay the proof or authorize device use. The five hidden SDK methods
and original baseline-configuration gap remain explicit.

Use the existing `inspect_attempt` API with the hash-bound
`observer_profile={path,sha256}` argument. The new profile SHA256 is
`9777227e47da035701cab6d056b33a9cf9e2400aa5358f16f98c1b10d8ec5a9d`.
Keep actual target identities and intended geometry `1000x1600@0`. A diagnostic
does not acquire a campaign role, pair or sequence. Old attempts retain their
old profiles and reports.

No metric estimator, numeric gate, sample count, deduplication, campaign order,
floating-runner assertion or eligibility rule changed. Eight synthetic controls
exercise both identities, cross-profile rejection, proof/source/audit binding,
geometry types, all phase/final identities, metric failures and mixed-observer
campaign rejection. No actual capture was reanalyzed in this change. Identity
support does not establish runtime or performance acceptance.

The later authorized first analysis of the new lookup diagnostic is a separate
receipt in `.tmp/control-usb-physical/active-lookup-analysis-01`. It retains two
unattributed callbacks and all three absolute p95 failures; neither this profile
addition nor the clean structural checks upgrade that result to acceptance.

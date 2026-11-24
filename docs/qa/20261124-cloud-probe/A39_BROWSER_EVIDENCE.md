# Browser ownership regression qualification — 24 November 2026

Library `a39b436bb5ab34466349ba35d8658ee02ac7310e` passes 561 JVM tests in
93 suites (zero failures/errors/skips), Android test compilation, and all nine
attached `ReverbBrowserChromeIntegrationTest` tests on CM. The two new cases
exercise throwing popup retirement and action admission that rebinds its owner.
The earlier seven assertions remain in the same run.

APK SHA-256: `ac57a7ed7bd08fdbda71eff3597bf599ac42f26754921194a83e17ea465b8e45`.
Package `smallthingz.ui.cloudqa`, UID 10711, owned display 262. All 48 recorded
phase events completed; JUnit reports `OK (9 tests)` in 10.819 seconds. The runner
released its display and all nine Activities. Root uninstalled the disposable
package, removed its three uploaded/generated files and released the CM claim.

The no-launch interval and before/after sampled primary-state digest match;
IME visibility remained hidden and the primary client/current-focus endpoint
matched. Event histories overlap. There was one new start-input event and three
tracker events with no identified QA relation; their attribution remains
unproven. Missing target fields and unqualified focused-window rows mean the
metadata reducer still reports `isolation_acceptance=not_established`. Endpoint
equality does not establish absence of transient primary effects.

Compressed raw receipts, build log, JVM XML and digests are in
[evidence-a39](evidence-a39/manifest.json). This bounded component run is not
normal Control app, physical input, real IME, TalkBack or performance acceptance.
The prior complete ad9 component batch remains separate historical evidence.

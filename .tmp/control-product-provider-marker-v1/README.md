# Prospective provider-read hot-path reduction

A two-line change in `ControlImport.kt:tunnelProviderBeforeSettingsRecovery`
constructs the device-protected recovery-marker path only when the credential
settings journal path is unavailable (`pending == null`). Parent is exact
`bd555487b3c746c65006b606fe1dab2ac7197977`; frozen903/06 is not modified or rebuilt.

## Concrete source and measurement link

The archived903/06 result, independently rehashed here as
`b77d82de04b19d6fd0eb55fea5cc95696b3d2b6fe58380a13e48bbf8d9eb2c4a`, has
navigation p95 overrun34.114171ms and p99 41.058761ms. All three p95 budgets fail.
It does not contain a product CPU breakdown or isolate the cause of those frames.

The exact candidate call chain is `showScreen -> render -> renderTunnelSettings
-> selectedTunnelProvider -> PhoneTunnel.provider ->
tunnelProviderBeforeSettingsRecovery`. Each completed tunnel-settings render
has at least three direct provider reads (selector plus two form visibility
checks); admission/binding paths add conditional reads. These remain fresh.
In the nonnull-pending branch, the existing code constructs a DP context and
resolves `noBackupFilesDir` before a short-circuit makes that marker unused.
The required CE rollback-marker/read and current-preference path are retained.

The retained earlier e4/9b CPU report includes selectedTunnelProvider's mapped
A0 symbol at3.04% and filesystem readAttributes at2.36% inclusive main event
weight. Those rows overlap, use an older app/observer and are not navigation
frame-aligned; neither percentage is an estimated saving. Exact mapping and
source hashes are in source-evidence.json and mapping-evidence.json.
[AOSP Android16 QPR2 ContextImpl](https://android.googlesource.com/platform/frameworks/base/+/android16-qpr2-release/core/java/android/app/ContextImpl.java)
creates a new context for device-protected storage, and its no-backup-directory
getter performs directory existence handling. Named-source bytes were fetched
and hashed; this establishes the mechanism, not the OEM implementation or cost.

## What changes, and what stays live

The patch removes one unused DP-context/directory resolution per helper call
with nonnull pending. It does not eliminate every DP access: the current
preference reader may still require its own device-protected context. No
provider caching, hidden UI suppression, accessibility change, telemetry change,
new dependency, library pin or budget change is introduced. Transaction locking,
CE rollback precedence, locked Direct Boot marker reads, bounded marker reads,
current-reader exceptions and fresh values on subsequent calls remain.

Eliminating an unused getter also eliminates its side effects and exceptions on
that branch. This is intentional, not universal arbitrary-Context callback
equivalence. Locked-path getter failures still propagate. We avoided the broader
alternatives of skipping intermediate credential binds or caching an entire
render's provider state because input cancellation, callback and concurrency
semantics would need additional justification.

## Focused actual host controls

One compile of exact baseline/candidate production helper regions, real host
filesystem/monitor/stream operations, a counting Context double, and cached
Gson/JSON host reader APIs. **19 candidate cases passed**. The original eager
source fails three intentionally new work-elision obligations; it is not being
reclassified as an old functional failure. Two incorrect variants are rejected:
skipping the locked marker fails8 cases; bypassing rollback fails5. All variants
compiled successfully. Source, generated Kotlin, commands, tool hashes and raw
logs are retained in host-controls-01/. No existing suite was repeated.

Cases include100 fresh current reads with0 unused context/directory getters,
rollback precedence, missing/oversized originals, locked absent/empty/16-byte/
17-byte/directory markers, current and locked-getter exceptions, repeated changed
values and transaction monitor exclusion. The Gson host API is not Android
JsonReader qualification; production parser code is unchanged. These are work
counts and correctness controls, not allocation profiles or latency measurements.

To reproduce, copy this compact test packet to a new owned RAM `.tmp` directory,
export the branch's actual ControlImport.kt there as ControlImport.candidate.kt,
then run `python3 -B run_host_controls.py`. Its exclusive host-controls-01 output
must not exist. The runner obtains exact parent helpers via Git, verifies the
only two-line source delta and uses the already cached compiler/host jars.
No production build or device operation is part of this command.

Actual903/06 remains the current frozen measurement. This prospective patch
needs a future deliberate integration/build and measurement decision; it is not
an explanation of the full overrun or a performance pass. Root's ordinary-input
trace remains the critical-path discriminator.

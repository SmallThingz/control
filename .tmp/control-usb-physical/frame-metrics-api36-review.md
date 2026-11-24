# Frozen ControlPerfMetrics: Android 16 / API 36 source review

Completed 2026-11-24 before the USB IME driver review; this record packages the
already completed findings. No app/observer edits, builds, new tests or device
actions were performed. Public AOSP reads, local source/hash inspection and SDK
`javap` inspection only.

**Outcome:** no wrong public metric ID, getter/field mapping, or callback-copy
defect found in the reviewed collector. This does not identify the cause of the
prior CM duplicate/deadline conflicts or establish an app performance defect.
All original failed recordings and strict acceptance gates remain unchanged.
No deduplication, deadline selection or waiver is justified by this review.

## Exact local identity

Collector SHA256:
`1a48573b8f0c51318f9b4f3cceeb53e382780e9c160e81525811232322cc851e`.
These three files independently matched:

- `app/src/androidTest/java/dev/aicore/app/phone/qa/ControlPerfMetrics.java`
- `.tmp/control-performance-campaign/protocol/ControlPerfMetrics.java`
- `.tmp/control-performance-replacement-01/binding-common-v8-01/observer_protocol_sources-0-ControlPerfMetrics.java`

Local lines 52–56 map public IDs; line 117 calls `copy.getMetric(id)`.
Lines 357–375 copy within the callback, then enqueue the independent object.
Lines 400–427 enqueue/dequeue/write once; loss is counted, not retried.
App build configuration declares compile SDK 37. Inspection of
`/workspace/android-toolchain/sdk/platforms/android-37.0/android.jar` with the
existing JDK's `javap -constants -public` confirmed the same 15 public IDs.

## Primary-source findings

AOSP `android16-release` resolved to commit
`99b01a65cc4c104933788b3143285ab6bae65827`.

1. **IDs and semantics match.** IDs 0–7 are unknown delay, input handling,
   animation, layout/measure, draw, sync, command issue and swap buffers.
   IDs 8–14 are total duration, first-draw boolean, intended-vsync timestamp,
   actual-vsync timestamp, GPU duration, deadline duration and timeline vsync ID.
   Total is `FrameCompleted - IntendedVsync`; deadline is
   `FrameDeadline - IntendedVsync`, not an absolute timestamp. GPU duration is
   `GpuCompleted - CommandSubmissionCompleted`. Concurrent stages must not be
   summed to reconstruct total. ID14 is runtime `jankApi()`-flag gated and can
   return -1; the collector preserves that unsupported value.
   [FrameMetrics definitions/getters, lines 285–375](https://android.googlesource.com/platform/frameworks/base/+/99b01a65cc4c104933788b3143285ab6bae65827/core/java/android/view/FrameMetrics.java#285).
   Fetched file SHA256:
   `603ab498b146465f091bc69385e973191cd7cb3337a794c3e186c0c80935bf50`.

2. **Copy lifetime is correct.** The public copy constructor allocates its own
   array and copies every timing entry. Native notification copies producer
   stats into a ring entry; JNI copies that entry into the Java array. The
   handler invokes the listener synchronously before fetching another buffer.
   Control copies before callback return, so deferred serialization does not
   retain the reused callback array.
   [Native copying, lines 52–88](https://android.googlesource.com/platform/frameworks/base/+/99b01a65cc4c104933788b3143285ab6bae65827/libs/hwui/jni/android_graphics_HardwareRendererObserver.cpp#52),
   [handler sequencing, lines 88–100](https://android.googlesource.com/platform/frameworks/base/+/99b01a65cc4c104933788b3143285ab6bae65827/graphics/java/android/graphics/HardwareRendererObserver.java#88).
   Fetched native/Java SHA256 respectively:
   `6e6f7641bc62f13f88d0d52bd9d9eed2d838371da371217d197a0c1b5c027052`,
   `cbb258b4f48c77641d947512deff922349243bd330e146f8e055f51c5844650f`.

3. **Platform facts do not resolve the old failures.** Window observers request
   `waitForPresentTime=false`; the reporter separates present/non-present paths.
   JankTracker can adjust FrameDeadline during triple buffering. The public
   vsync ID correlates with a timeline; it has no documented unique-callback
   guarantee. None of this proves why the actual OEM reports contain duplicate
   IDs or conflicting deadlines, nor establishes physical presentation timing.
   [Window observer](https://android.googlesource.com/platform/frameworks/base/+/99b01a65cc4c104933788b3143285ab6bae65827/core/java/android/view/FrameMetricsObserver.java#43),
   [reporter filtering](https://android.googlesource.com/platform/frameworks/base/+/99b01a65cc4c104933788b3143285ab6bae65827/libs/hwui/FrameMetricsReporter.cpp#46),
   [deadline adjustment](https://android.googlesource.com/platform/frameworks/base/+/99b01a65cc4c104933788b3143285ab6bae65827/libs/hwui/JankTracker.cpp#192).

## Limits and prior record

This is AOSP/API and frozen-collector source verification, not inspection of the
OEM's actual framework binary or proof of its runtime behavior. USB FrameMetrics
eligibility and callback/presentation correlation remain unverified by this work.
The successful private-resume JUnit invocation does not validate these metrics.

The retained earlier review is
`docs/qa/20261124-control-app/performance/METRIC_ELIGIBILITY.md`, section
"Callback correlation: next independent diagnostic" at line 94. This review
reconfirmed it and added explicit SDK37 constant and native/deep-copy checks.

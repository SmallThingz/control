# Integration approval timer controls

These seven JVM controls check that completed integration approvals release their
queued timeout captures. Pending approvals and completed offscreen consent holds
keep their deadline until completion, matching host resume, or expiry.

`prepare.mjs` copies three production members verbatim from each source:
`IntegrationConsent`, `integrationHostResumed`, and `respondToIntegration`. It uses
the full actual `PhoneSessionOwnership.kt`, requiring identical ownership bytes
in both lanes. The tests and scaffold are the original reviewed fixture, not a
second implementation of completion or resume logic.

## Prepare sources

From the repository root, with a newly selected output directory:

```sh
node tools/qa/integration-timer/prepare.mjs \
  --repo . \
  --parent-ref 2b5f81118701c0aa142c912fab0a533736301e64 \
  --out "$OUT"
```

`OUT` must be set to a new, resource-owner-approved directory. No compiler or test
is started by this command. The candidate defaults to the working-tree
`app/src/main/java/dev/aicore/app/phone/PhoneSession.kt`; an isolated candidate can
be supplied with `--candidate-source`. Relative source arguments resolve against
`--repo`. Existing output is never replaced.

Node.js 18 or newer is required; only built-in modules are used. The generated
`manifest.mjs` exports a native JavaScript `manifest` constant and the command
prints its path, byte count and SHA-256 as text. No JSON files are written.

The manifest records whole-source hashes, exact selected-member hashes, generated
subject hashes, test roster, parent commit and output hashes. Ambiguous anchors,
changed consent shape, different ownership bodies, changed test/scaffold pins or
concurrent source changes stop preparation. Review changed source signatures or
new dependencies explicitly; do not substitute another mock to make compilation
pass. Updating tests/scaffold requires reviewing and refreshing
the native JavaScript constants in `fixture-inputs.mjs`.

## Compile/run after resource admission

Use the repository's coordinated Kotlin JVM compiler, stdlib, JUnit 4 and Hamcrest
artifacts; retain their exact versions/hashes with execution evidence. Compile
parent and candidate into separate fresh class directories. Each explicit closure
is only:

- `<lane>-subject.kt`
- `PhoneSessionOwnership.kt`
- `IntegrationApprovalTimerTest.kt`

Do not compile the Android `PhoneSession.kt` alongside its generated subject.
Run `org.junit.runner.JUnitCore dev.aicore.app.phone.IntegrationApprovalTimerTest`
for each lane with its own class directory and the pinned runtime dependencies.
Retain both compilation and test exits/logs and the preparation manifest. A
compiler/dependency failure is not a qualifying negative.

For baseline `2b5f`, Root's original seven-control execution compiled successfully
and reported four assertion failures. This is supplied historical evidence, not
an execution performed by this preparation tool. The decisive original-source
failure is `completedSuccessFailureAndCancellationReleaseDeadlineCapture`:
`completed approval must release its deadline capture expected:<0> but was:<1>`.
Root subsequently reported the candidate compiled and all seven controls passed.
No runtime was repeated while preparing this durable fixture. Future revisions
still require their own execution; do not infer PASS from source preparation or
substitute an arbitrary failure count for named assertions.

## Boundaries

The timer queue and clock are deterministic in-memory adapters. The actual
production lambdas are queued, and cancellation physically removes those queue
entries. Claim succeeds synchronously; JSON/report collection and Presentation
are synthetic. No network, provider, Activity, Android runtime, GC, sleep, device,
backend launch or memory benchmark is needed.

This validates selected production timer/ownership logic, **not** the complete
PhoneSession, Android Handler implementation, provider Binder or lifecycle wiring.
A zero queued-capture count is not proof of total heap reclamation: test locals
can still hold callbacks. It does not establish a PSS improvement.

Production uses Handler tokens, not a Future assigned after scheduling. The
registration control deliberately fires the timer before registration returns;
this is stronger than normal main-thread Handler ordering and checks that no
late handle assignment can resurrect a capture. It does not claim an observed
Android scheduling race.

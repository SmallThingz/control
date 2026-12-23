# PhoneSession idle-worker control

This is a standalone host control, deliberately outside Android app unit-test source sets.
Do not add it to `app/src/test`, the Gradle test classpath, or an ordinary unit-test suite.
It reads the actual compiled `PhoneSession.worker` static field and shuts that executor down
in `finally`, so each candidate or parent arm MUST be launched in its own Java process.

Compile this one Java source into a dedicated output directory using the existing JDK,
JUnit 4 and the bound app/shared/Kotlin/Android class-resolution dependencies. No production
source extraction or copied factory is allowed. This does not require Robolectric or native
assets. Compilation and execution use the coordinator's existing serial resource slot.

Run exactly this main class in a fresh process, with the evidence-bound classpath:

```
java -Xmx256m -ea -cp <control-classes>:<bound-runtime> dev.aicore.app.phone.PhoneSessionWorkerFactoryControl
```

The program has no selector arguments and runs one method. Natural exit 0 plus
`phone_session_worker_cases=1`, `phone_session_worker_failures=0` qualifies the candidate.
For the separately launched parent arm, insert the exact retained parent `PhoneSession`
prefix family before candidate app classes. Require the explicit `IW19-01: actual
PhoneSession worker must release its thread after FIFO drains` assertion, one failure and
natural exit 1; setup/linkage errors are not evidence. Label this a partial-class parent
control, never a whole-parent app. Preserve both streams and all attempts, and wait for
natural completion without automatic timeout/kill. The control creates no PhoneSession
instance, Android component, service, transport, or device connection.

The test shortens only the selected idle pool's interval to 20 ms. Production stays at
15 seconds. It exercises in-flight protection, global FIFO including cleanup/new-session
ordering, idle thread exit with an open executor, and restart on a new worker. It does not
measure installed memory savings or run actual session Stop/network cleanup.

package app.smallthingz.injector

import java.util.ArrayDeque
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class SensorApplicationDetailsContentTest {
    @Test fun friendlyLabelsRetainGrantAndFeatureDistinctions() {
        val result = sensorApplicationDeclarationSections(SensorApplicationDeclarations(
            listOf(SensorDeclaredPermission("android.permission.BODY_SENSORS", false),
                SensorDeclaredPermission("android.permission.BODY_SENSORS", false),
                SensorDeclaredPermission("android.permission.HIGH_SAMPLING_RATE_SENSORS", true),
                SensorDeclaredPermission("android.permission.health.READ_HEART_RATE", null)),
            listOf(SensorDeclaredFeature("android.hardware.sensor.heartrate", false),
                SensorDeclaredFeature("android.hardware.sensor.accelerometer", true)),
        ))
        assertEquals(2, result.size)
        assertEquals(1, Regex("Body/heart-rate sensors").findAll(result[0].text).count())
        assertTrue(result[0].text.contains("Body/heart-rate sensors — Requested, not granted"))
        assertTrue(result[0].text.contains("High-rate motion sampling — Granted"))
        assertTrue(result[0].text.contains("Heart rate — Requested; grant status unavailable"))
        assertEquals("Accelerometer (required)\nHeart-rate sensor (optional)", result[1].text)
        assertFalse(result.any { it.text.contains("active sensor use") })
    }

    @Test fun permissionlessMotionAndEmptyDeclarationsDoNotClaimNoAccess() {
        val result = sensorApplicationDeclarationSections(SensorApplicationDeclarations(emptyList(), emptyList()))
        assertTrue(result[0].text.startsWith("None requested."))
        assertTrue(result[0].text.contains("Ordinary accelerometer/gyroscope access needs no permission."))
        assertEquals("None declared.", result[1].text)
    }

    @Test fun genericApiEvidenceNeverInventsExactSensors() {
        val text = sensorApplicationEvidence(SensorEvidence.CODE)
        assertEquals("Sensor API detected; exact sensor types are unknown.", text)
        for (type in listOf("accelerometer", "gyroscope", "proximity", "heart rate")) assertFalse(text.contains(type, true))
    }

    @Test fun observationsAreHistoricalAndDeclarationsAreNotObservations() {
        assertEquals("Previously observed sensor use; exact sensor types are unknown.", sensorApplicationEvidence(SensorEvidence.OBSERVED))
        assertEquals("Sensor permissions or features declared; actual use is unknown.", sensorApplicationEvidence(SensorEvidence.DECLARED))
    }

    @Test fun partialDeclarationsAndUnknownEvidenceDoNotClaimAbsence() {
        val sections = sensorApplicationDeclarationSections(SensorApplicationDeclarations(emptyList(), emptyList(), true))
        assertTrue(sections.take(2).all { it.text.startsWith("None in the inspected declarations.") })
        assertEquals("Partial details", sections.last().title)
        assertTrue(sensorApplicationEvidence(SensorEvidence.UNKNOWN).contains("actual use is unknown"))
        assertTrue(sensorApplicationEvidence(SensorEvidence.NONE).contains("sensor access is still possible"))
    }

    @Test fun scopeSeparatesCameraMicrophoneAndActivityRecognition() {
        assertEquals("Blocking covers raw sensors. Camera and microphone access are unchanged.", SENSOR_APPLICATION_BLOCKING_SCOPE)
        val sections = sensorApplicationDeclarationSections(SensorApplicationDeclarations(
            listOf(SensorDeclaredPermission("android.permission.ACTIVITY_RECOGNITION", true)), emptyList()))
        assertTrue(sections[0].text.contains("Step detection/activity recognition — Granted"))
        assertTrue(sections[0].text.contains("outside this blocker's scope"))
    }

    @Test fun android16SensorPermissionsAreExactAndDoNotIncludeHistoricalHealthData() {
        for (permission in listOf("READ_HEART_RATE", "READ_OXYGEN_SATURATION", "READ_SKIN_TEMPERATURE", "READ_HEALTH_DATA_IN_BACKGROUND"))
            assertTrue(sensorApplicationPermissionLabels.containsKey("android.permission.health.$permission"))
        assertFalse(sensorApplicationPermissionLabels.containsKey("android.permission.health.READ_HEALTH_DATA_HISTORY"))
        assertFalse(sensorApplicationPermissionLabels.containsKey("android.permission.health.READ_STEPS"))
    }
}

class SensorApplicationDetailsRequestTest {
    private class QueuedDispatcher : CoroutineDispatcher() {
        val tasks = ArrayDeque<Runnable>()
        override fun dispatch(context: CoroutineContext, block: Runnable) { tasks.addLast(block) }
        fun drain() { while (tasks.isNotEmpty()) tasks.removeFirst().run() }
    }
    private val declarations = SensorApplicationDeclarations(emptyList(), emptyList())
    private val ready = SensorApplicationDetailsResult.Ready(declarations)

    @Test fun closeBeforeDispatchClearsPublisherWithoutCancellingExternalRead() {
        val dispatcher = QueuedDispatcher()
        val scope = CoroutineScope(SupervisorJob() + dispatcher)
        val external = CompletableDeferred<SensorApplicationDetailsResult>()
        val request = SensorApplicationDetailsRequest(scope, external, { _, _ -> fail("Stale result") })
        try {
            request.start(); request.close(); request.start(); dispatcher.drain()
            assertFalse(external.isCancelled)
            assertNull(field(request, "publisher")); assertNull(field(request, "pending"))
            external.complete(ready); dispatcher.drain()
        } finally { request.close(); scope.cancel() }
    }

    @Test fun independentTimeoutClearsPublisherWhileReadRemainsBlockedAndAdmissionOccupied() = runBlocking {
        val workerScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val presentationScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val calls = AtomicInteger()
        // Worker receives only an identifier; it has no access to request/publisher/presentation.
        val lookup = SensorApplicationDetailsLookup<String>(workerScope) {
            calls.incrementAndGet()
            entered.countDown()
            check(release.await(5, TimeUnit.SECONDS)) { "Fixture must release worker" }
            ready
        }
        val external = lookup.submit("example.app")
        assertTrue(entered.await(2, TimeUnit.SECONDS))
        val published = CompletableDeferred<String?>()
        val deliveries = AtomicInteger()
        val request = SensorApplicationDetailsRequest(presentationScope, external, { result, failure ->
            assertNull(result)
            deliveries.incrementAndGet()
            published.complete(failure)
        }, timeoutMillis = 30)
        try {
            request.start()
            assertEquals(SensorApplicationDetailsResult.Failure.TIMEOUT.message, withTimeout(2_000) { published.await() })
            assertFalse("Blocked worker outlives the presentation deadline", external.isCompleted)
            assertNull(field(request, "publisher")); assertNull(field(request, "pending"))
            request.close()
            assertFalse(external.isCancelled)
            repeat(3) {
                assertEquals(SensorApplicationDetailsResult.Failure.BUSY, lookup.submit("other.app").await())
            }
            assertEquals(1, calls.get())
            release.countDown()
            assertEquals(ready, withTimeout(2_000) { external.await() })
            assertEquals("Late completion cannot republish", 1, deliveries.get())
            assertEquals(ready, withTimeout(2_000) { lookup.submit("next.app").await() })
            assertEquals("Busy requests were rejected, never queued", 2, calls.get())
        } finally {
            release.countDown(); request.close(); presentationScope.cancel()
            withTimeout(2_000) { external.await() }
            workerScope.cancel()
        }
    }

    @Test fun closeWhileReadBlockedClearsPublisherAndDoesNotReleaseAdmission() = runBlocking {
        val workerScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val presentationScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val lookup = SensorApplicationDetailsLookup<String>(workerScope) {
            entered.countDown()
            check(release.await(5, TimeUnit.SECONDS))
            ready
        }
        val external = lookup.submit("example.app")
        assertTrue(entered.await(2, TimeUnit.SECONDS))
        val request = SensorApplicationDetailsRequest(presentationScope, external, { _, _ -> fail("Closed publisher") })
        try {
            request.start(); request.close()
            assertNull(field(request, "publisher")); assertNull(field(request, "pending"))
            assertFalse(external.isCancelled)
            assertEquals(SensorApplicationDetailsResult.Failure.BUSY, lookup.submit("example.app").await())
            release.countDown()
            assertEquals(ready, withTimeout(2_000) { external.await() })
        } finally {
            release.countDown(); request.close(); presentationScope.cancel()
            withTimeout(2_000) { external.await() }
            workerScope.cancel()
        }
    }

    @Test fun identityChangeAndWorkerFailureKeepDistinctGuidanceAndClearTerminalPublisher() = runBlocking {
        val dispatcher = QueuedDispatcher()
        val scope = CoroutineScope(SupervisorJob() + dispatcher)
        try {
            for (outcome in listOf(SensorApplicationDetailsResult.Failure.IDENTITY_CHANGED,
                SensorApplicationDetailsResult.Failure.NOT_FOUND, SensorApplicationDetailsResult.Failure.UNAVAILABLE,
                SensorApplicationDetailsResult.Failure.BUSY)) {
                val delivered = mutableListOf<String?>()
                val request = SensorApplicationDetailsRequest(scope, CompletableDeferred(outcome), { result, failure ->
                    assertNull(result); delivered += failure
                })
                request.start(); dispatcher.drain()
                assertEquals(listOf(outcome.message), delivered)
                assertNull(field(request, "publisher")); assertNull(field(request, "pending"))
                request.close()
            }
            assertEquals("App identity changed. Reopen the apps page.", SensorApplicationDetailsResult.Failure.IDENTITY_CHANGED.message)
            val lookup = SensorApplicationDetailsLookup<String>(scope) { throw SecurityException("Private error") }
            val failed = lookup.submit("example.app")
            dispatcher.drain()
            assertEquals(SensorApplicationDetailsResult.Failure.UNAVAILABLE, failed.await())
            val next = lookup.submit("next.app")
            dispatcher.drain()
            assertEquals(SensorApplicationDetailsResult.Failure.UNAVAILABLE, next.await())
        } finally { scope.cancel() }
    }

    @Test fun successfulPresentationClearsPublisherBeforeCallback() {
        val dispatcher = QueuedDispatcher()
        val scope = CoroutineScope(SupervisorJob() + dispatcher)
        lateinit var request: SensorApplicationDetailsRequest
        var calls = 0
        request = SensorApplicationDetailsRequest(scope, CompletableDeferred(ready), { result, failure ->
            calls++
            assertEquals(declarations, result); assertNull(failure)
            assertNull(field(request, "publisher")); assertNull(field(request, "pending"))
        })
        try { request.start(); dispatcher.drain(); assertEquals(1, calls) }
        finally { request.close(); scope.cancel() }
    }

    private fun field(owner: Any, name: String): Any? = owner.javaClass.getDeclaredField(name)
        .apply { isAccessible = true }.get(owner)
}

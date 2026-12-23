package app.smallthingz.injector

import android.app.Application
import java.io.File
import java.time.Duration
import java.util.concurrent.Executor
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSystemClock
import smallthingz.ui.components.NativeThemeMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], manifest = Config.NONE, application = Application::class)
class ControlPermissionRequestsTest {
    private val app: Application get() = RuntimeEnvironment.getApplication()
    private fun caller(check: () -> Unit = {}) = ControlAccess.Caller(12345, "test.client", "signer",
        authorization = ControlAuthorization(check))

    @Test fun consumedTicketRetainsJobUntilActualCompletionAndCannotBeReplayed() {
        var releases = 0
        var checks = 0
        lateinit var check: () -> Unit
        lateinit var finish: (Exception?) -> Unit
        val token = ControlPermissionRequests.issue(caller { checks++ }, Capability.ROOT, { releases++ }) { throw it }
        ControlPermissionRequests.consume(app, token) { capability, authorization, completion ->
            assertEquals(Capability.ROOT, capability)
            check = authorization
            finish = completion
        }
        assertEquals(1, checks)
        assertEquals(0, releases)
        ControlPermissionRequests.cancel(token)
        ControlPermissionRequests.consume(app, token) { _, _, _ -> fail("Ticket replayed") }
        assertEquals(0, releases)
        check()
        assertEquals(2, checks)
        finish(null)
        finish(SecurityException("Duplicate callback"))
        assertEquals(1, releases)
    }

    @Test fun revokeBetweenActivityAndRootDispatchReportsFailureAndReleasesWithoutPrompting() {
        var allowed = true
        var releases = 0
        var failure: Exception? = null
        var prompts = 0
        val work = ArrayDeque<Runnable>()
        val root = RootAccess(Executor(work::addLast), { false }, { fail("Revoked request remembered consent") },
            { File("/fixture/su") }, { _, _ -> prompts++; CapabilityState.GRANTED }, { 1L }, {})
        val token = ControlPermissionRequests.issue(caller {
            if (!allowed) throw SecurityException("Original job revoked")
        }, Capability.ROOT, { releases++ }) { failure = it }
        ControlPermissionRequests.consume(app, token) { _, authorization, completion ->
            root.refresh(RootAccess.Request.EXPLICIT, authorization).whenComplete { _, error ->
                completion(error as? Exception)
            }
        }
        assertEquals(0, releases)
        allowed = false
        work.removeFirst().run()
        assertEquals(0, prompts)
        assertTrue(failure is SecurityException)
        assertEquals(1, releases)
    }

    @Test fun synchronousDispatchAndDispatchFailureBothReleaseOnce() {
        for (throws in listOf(false, true)) {
            var releases = 0
            var failures = 0
            val token = ControlPermissionRequests.issue(caller(), Capability.OVERLAY, { releases++ }) { failures++ }
            ControlPermissionRequests.consume(app, token) { _, authorization, completion ->
                authorization()
                if (throws) throw IllegalStateException("Launch failed")
                completion(null)
            }
            assertEquals(1, releases)
            assertEquals(if (throws) 1 else 0, failures)
        }
    }

    @Test fun deniedInitialGateNeverDispatchesAndReleases() {
        var releases = 0
        val token = ControlPermissionRequests.issue(caller { throw SecurityException("Revoked") },
            Capability.ROOT, { releases++ }) { fail("Expected existing gate denial semantics") }
        ControlPermissionRequests.consume(app, token) { _, _, _ -> fail("Unauthorized dispatch") }
        assertEquals(1, releases)
    }

    @Test fun cancellationAndExpiredTicketCannotDispatchOrDoubleRelease() {
        var releases = 0
        val cancelled = ControlPermissionRequests.issue(caller(), Capability.ROOT, { releases++ }) { throw it }
        ControlPermissionRequests.cancel(cancelled)
        ControlPermissionRequests.cancel(cancelled)
        ControlPermissionRequests.consume(app, cancelled) { _, _, _ -> fail("Cancelled dispatch") }
        val expired = ControlPermissionRequests.issue(caller(), Capability.ROOT, { releases++ }) { throw it }
        ShadowSystemClock.advanceBy(Duration.ofSeconds(121))
        ControlPermissionRequests.consume(app, expired) { _, _, _ -> fail("Expired dispatch") }
        ControlPermissionRequests.cancel(expired)
        assertEquals(2, releases)
    }

    @Test fun throwingFailureReporterStillReleasesOriginalJob() {
        var releases = 0
        lateinit var finish: (Exception?) -> Unit
        val token = ControlPermissionRequests.issue(caller(), Capability.ROOT, { releases++ }) {
            throw IllegalStateException("Receipt store unavailable")
        }
        ControlPermissionRequests.consume(app, token) { _, _, completion -> finish = completion }
        assertThrows(IllegalStateException::class.java) { finish(SecurityException("Revoked")) }
        finish(null)
        assertEquals(1, releases)
    }
}

/** Hold persistence independently of selection: the check must guard the actual queued write. */
class ControlThemeAuthorizationTest {
    @Test fun deniedWriteDoesNotClaimPreviouslyUncertainStorageWasRestored() {
        val queue = ThemeTestQueue()
        var writes = 0
        var result: InjectorThemeWriteResult? = null
        val controller = InjectorThemeController(NativeThemeMode.SYSTEM,
            persist = { _, _ ->
                writes++
                InjectorThemeWriteResult.Failed(IllegalStateException("Storage unavailable"), false)
            },
            mirror = {}, execute = queue::enqueue, dispatch = queue::dispatch)
        controller.select(NativeThemeMode.DARK)
        queue.runNext()
        assertFalse(controller.persistenceState.value.confirmed)

        controller.select(NativeThemeMode.LIGHT, beforePersist = { throw SecurityException("Revoked") }) {
            result = it
        }
        queue.runNext()
        assertEquals(1, writes)
        assertFalse(controller.persistenceState.value.confirmed)
        assertFalse((result as InjectorThemeWriteResult.Failed).rollbackConfirmed)
        assertNull(controller.failure.value)
    }

    @Test fun revokedBetweenSelectionAndPersistenceNeverWritesMirrorsOrOffersUiRetry() {
        val queue = ThemeTestQueue()
        var allowed = true
        var writes = 0
        var mirrors = 0
        var checks = 0
        var result: InjectorThemeWriteResult? = null
        val controller = InjectorThemeController(NativeThemeMode.SYSTEM,
            persist = { _, _ -> writes++; InjectorThemeWriteResult.Saved },
            mirror = { mirrors++ }, execute = queue::enqueue, dispatch = queue::dispatch)
        controller.select(NativeThemeMode.DARK, beforePersist = {
            checks++
            if (!allowed) throw SecurityException("Original grant revoked")
        }) { result = it }
        assertEquals(0, checks)
        assertEquals(NativeThemeMode.DARK, controller.mode)
        allowed = false
        queue.runNext()
        assertEquals(1, checks)
        assertEquals(0, writes)
        assertEquals(0, mirrors)
        assertEquals(NativeThemeMode.SYSTEM, controller.mode)
        assertEquals(NativeThemeMode.SYSTEM, controller.persistenceState.value.mode)
        assertNull(controller.failure.value)
        assertTrue((result as InjectorThemeWriteResult.Failed).rollbackConfirmed)
    }

    @Test fun allowedWriteChecksImmediatelyBeforePersistAndCompletesAfterPublish() {
        val queue = ThemeTestQueue()
        val events = mutableListOf<String>()
        val controller = InjectorThemeController(NativeThemeMode.SYSTEM,
            persist = { _, _ -> events += "persist"; InjectorThemeWriteResult.Saved },
            mirror = { events += "mirror" }, execute = queue::enqueue, dispatch = queue::dispatch)
        controller.select(NativeThemeMode.DARK, beforePersist = { events += "job check" }) {
            assertEquals(InjectorThemeWriteResult.Saved, it)
            events += "complete"
        }
        assertTrue(events.isEmpty())
        queue.runWork()
        assertEquals(listOf("job check", "persist", "mirror"), events)
        queue.deliver()
        assertEquals(listOf("job check", "persist", "mirror", "complete"), events)
    }

    @Test fun failedAuthorizationStorageDoesNotWriteOrOverwriteALaterUiSelection() {
        val queue = ThemeTestQueue()
        val writes = mutableListOf<NativeThemeMode>()
        val controller = InjectorThemeController(NativeThemeMode.SYSTEM,
            persist = { _, selected -> writes += selected; InjectorThemeWriteResult.Saved },
            mirror = {}, execute = queue::enqueue, dispatch = queue::dispatch)
        controller.select(NativeThemeMode.DARK, beforePersist = { error("Grant store unavailable") })
        controller.select(NativeThemeMode.LIGHT) // Ordinary UI has no SDK authorization dependency.
        queue.runNext()
        assertTrue(writes.isEmpty())
        assertEquals(NativeThemeMode.LIGHT, controller.mode)
        queue.runNext()
        assertEquals(listOf(NativeThemeMode.LIGHT), writes)
        assertEquals(NativeThemeMode.LIGHT, controller.persistenceState.value.mode)
        assertNull(controller.failure.value)
    }
}

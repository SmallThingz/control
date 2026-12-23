package app.smallthingz.injector

import android.app.Application
import android.os.Looper
import android.view.View
import androidx.activity.ComponentActivity
import app.smallthingz.injector.SettingsPermissionResultRoutes.Kind
import java.io.File
import java.util.concurrent.Executor
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], manifest = Config.NONE, application = Application::class)
class SettingsPermissionRequestTest {
    class FocusedActivity : ComponentActivity() {
        override fun hasWindowFocus() = true
    }

    @Test fun closedVisitCompletesWithoutCheckingOrDispatching() {
        val controller = Robolectric.buildActivity(FocusedActivity::class.java).create()
        val activity = controller.get()
        val session = session(activity)
        try {
            session.close()
            var completions = 0
            session.requestManually(Capability.ROOT, { fail("Closed visit checked authorization") }) {
                assertNull(it)
                completions++
            }
            assertEquals(1, completions)
        } finally { session.close(); controller.destroy() }
    }

    @Test fun synchronousSettingsLaunchCompletesOnlyAfterDispatch() {
        val controller = Robolectric.buildActivity(FocusedActivity::class.java).create()
        val activity = controller.get()
        val session = session(activity)
        try {
            var completions = 0
            session.requestManually(Capability.OVERLAY, { assertEquals(0, completions) }) {
                assertNull(it)
                assertNotNull(shadowOf(activity).nextStartedActivity)
                completions++
            }
            assertEquals(1, completions)
        } finally { session.close(); controller.destroy() }
    }

    @Test fun rootCompletionReleasesJobAfterVisitClosesWithoutWaitingForMainCallback() {
        val controller = Robolectric.buildActivity(FocusedActivity::class.java).create()
        val activity = controller.get()
        val tasks = ArrayDeque<Runnable>()
        val events = mutableListOf<String>()
        val root = RootAccess(Executor(tasks::addLast), { false }, {}, { File("/fixture/su") },
            { _, _ -> events += "identity"; CapabilityState.DENIED }, { 1L }, {})
        val field = CapabilityAccess::class.java.getDeclaredField("rootAccess").apply { isAccessible = true }
        val previous = field.get(CapabilityAccess)
        field.set(CapabilityAccess, root)
        val session = session(activity)
        try {
            session.onResume()
            session.requestManually(Capability.ROOT, { events += "authorize" }) {
                assertNull(it)
                events += "released"
            }
            assertEquals(listOf("authorize"), events)
            session.close()
            tasks.removeFirst().run()
            assertEquals(listOf("authorize", "authorize", "identity", "released"), events)
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(1, events.count { it == "released" })
        } finally {
            session.close()
            field.set(CapabilityAccess, previous)
            controller.destroy()
        }
    }

    @Test fun queuedAuthorizationFailureRetiresPendingPromptWithoutIdentityOrReplay() {
        val controller = Robolectric.buildActivity(FocusedActivity::class.java).create()
        val activity = controller.get()
        val tasks = ArrayDeque<Runnable>()
        val root = RootAccess(Executor(tasks::addLast), { false }, { fail("Unauthorized consent") },
            { File("/fixture/su") }, { _, _ -> fail("Unauthorized prompt"); CapabilityState.GRANTED }, { 1L }, {})
        val field = CapabilityAccess::class.java.getDeclaredField("rootAccess").apply { isAccessible = true }
        val previous = field.get(CapabilityAccess)
        field.set(CapabilityAccess, root)
        val session = session(activity)
        try {
            var allowed = true
            var completions = 0
            session.onResume()
            session.requestManually(Capability.ROOT, { if (!allowed) throw SecurityException("Original job revoked") }) {
                assertTrue(it is SecurityException)
                completions++
            }
            assertEquals(PermissionPromptSequence.Prompt.ROOT, session.pending)
            allowed = false
            tasks.removeFirst().run()
            assertEquals(1, completions)
            shadowOf(Looper.getMainLooper()).idle()
            assertNull(session.pending)
            assertTrue(tasks.isEmpty())
            assertEquals(1, completions)
        } finally {
            session.close()
            field.set(CapabilityAccess, previous)
            controller.destroy()
        }
    }

    private fun session(activity: ComponentActivity): SettingsPermissionSession {
        DeviceTweaks.prefs(activity).edit().clear().commit()
        return SettingsPermissionSession(activity, View(activity), SettingsPermissionHost(activity),
            publish = {}, readOverview = { emptyList() }, overviewExecutor = Executor { },
            readRootState = { CapabilityState.UNKNOWN })
    }
}

class SettingsPermissionResultRoutesTest {
    @Test fun anOccupiedRouteCannotBeReassignedToAnotherVisit() {
        val routes = SettingsPermissionResultRoutes()
        routes.reserve(Kind.BATTERY, "old")
        assertThrows(IllegalStateException::class.java) { routes.reserve(Kind.BATTERY, "new") }
        assertEquals("old", routes.owner(Kind.BATTERY))
        assertFalse(routes.canAttach("new"))
        routes.release(Kind.BATTERY, "new")
        assertEquals(1, routes.count(Kind.BATTERY))
        assertEquals("old", routes.complete(Kind.BATTERY))
        assertTrue(routes.canAttach("new"))
    }

    @Test fun bothKindsAndEveryKnownSameVisitLaunchRetainOwnershipUntilConsumed() {
        val routes = SettingsPermissionResultRoutes()
        routes.reserve(Kind.BATTERY, "old")
        routes.reserve(Kind.BATTERY, "old")
        routes.reserve(Kind.NOTIFICATIONS, "old")
        assertEquals("old", routes.complete(Kind.BATTERY))
        assertFalse(routes.canAttach(null))
        assertEquals("old", routes.complete(Kind.NOTIFICATIONS))
        assertFalse(routes.canAttach("new"))
        assertEquals("old", routes.complete(Kind.BATTERY))
        assertTrue(routes.canAttach(null))
        assertNull(routes.complete(Kind.BATTERY))
    }

    @Test fun aFailedSameVisitLaunchReleasesOnlyItsReservation() {
        val routes = SettingsPermissionResultRoutes()
        routes.reserve(Kind.NOTIFICATIONS, "visit")
        routes.reserve(Kind.NOTIFICATIONS, "visit")
        routes.release(Kind.NOTIFICATIONS, "visit")
        assertEquals(1, routes.count(Kind.NOTIFICATIONS))
        assertFalse(routes.canAttach(null))
        assertEquals("visit", routes.complete(Kind.NOTIFICATIONS))
        assertTrue(routes.canAttach(null))
    }

    @Test fun restoredCountsNeverInventOrExpireResults() {
        val routes = SettingsPermissionResultRoutes()
        routes.restore(Kind.BATTERY, "retired", 2)
        assertFalse(routes.canAttach(null))
        routes.complete(Kind.BATTERY)
        assertEquals(1, routes.count(Kind.BATTERY))
        assertFalse("A missing/coalesced callback must not silently free attribution", routes.canAttach("new"))
        assertThrows(IllegalStateException::class.java) { routes.restore(Kind.BATTERY, "new", 1) }
    }
}

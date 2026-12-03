package app.smallthingz.injector

import android.app.Application
import android.os.Looper
import android.view.View
import androidx.activity.ComponentActivity
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File
import java.util.concurrent.Executor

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

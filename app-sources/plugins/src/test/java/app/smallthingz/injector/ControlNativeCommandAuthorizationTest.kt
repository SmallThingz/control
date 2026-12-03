package app.smallthingz.injector

import android.app.Application
import android.os.Looper
import app.smallthingz.injector.awake.ScreenAwakeCapability
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import java.util.concurrent.ExecutionException

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], manifest = Config.NONE, application = Application::class)
@LooperMode(LooperMode.Mode.PAUSED)
class ControlNativeCommandAuthorizationTest {
    @Test fun postedSettingsChecksAtMainDispatchAndReportsRevocationThroughFuture() {
        var allowed = true
        var checks = 0
        val future = ScreenAwakeCapability.updateSettings("installation", "session", "indefinite", "pause") {
            checks++
            if (!allowed) throw SecurityException("Original grant revoked")
        }
        assertEquals(0, checks)
        allowed = false
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(1, checks)
        assertTrue(assertThrows(ExecutionException::class.java) { future.get() }.cause is SecurityException)
    }

    @Test fun explicitReleaseCanBeDeniedWithoutDisablingOrdinaryCleanup() {
        val denied = ScreenAwakeCapability.release("installation") { error("SDK unavailable") }
        assertFalse(denied.isDone)
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(assertThrows(ExecutionException::class.java) { denied.get() }.cause is IllegalStateException)
        val cleanup = ScreenAwakeCapability.release("installation")
        shadowOf(Looper.getMainLooper()).idle()
        assertFalse(cleanup.get().active)
    }
}

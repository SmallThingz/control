package app.smallthingz.injector

import android.app.Application
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28, 29], manifest = Config.NONE, application = Application::class)
class CollectorApiCompatibilityTest {
    @Test fun rejectsOlderSdkBeforeDispatch() {
        var startCalled = false
        val rejection = assertThrows(UnsupportedOperationException::class.java) {
            localMiuiCollectEof(ProcessBuilder()) {
                startCalled = true
                error("Unexpected start")
            }
        }
        assertEquals("Nonblocking output collection requires Android API 30.", rejection.message)
        assertFalse(startCalled)
    }
}

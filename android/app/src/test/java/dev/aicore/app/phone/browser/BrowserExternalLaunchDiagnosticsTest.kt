package dev.aicore.app.phone.browser

import android.content.ActivityNotFoundException
import android.content.ContextWrapper
import android.content.Intent
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = android.app.Application::class, manifest = Config.NONE, sdk = [35])
class BrowserExternalLaunchDiagnosticsTest {
    @Test fun actualLaunchOutcomeDoesNotConfuseMissingAppAndPermissionDenial() {
        val target = browserExternalTarget(BROWSER_EXTERNAL_VIEW_ACTION, "fixture-app://return", "dev.fixture.receiver")!!
        for (outcome in BrowserExternalLaunch.entries) {
            var calls = 0
            val context = object : ContextWrapper(RuntimeEnvironment.getApplication()) {
                override fun startActivity(intent: Intent) {
                    calls++
                    assertEquals("fixture-app://return", intent.dataString)
                    assertEquals("dev.fixture.receiver", intent.getPackage())
                    assertEquals(setOf(Intent.CATEGORY_BROWSABLE), intent.categories)
                    assertNull(intent.extras)
                    assertNull(intent.clipData)
                    when (outcome) {
                        BrowserExternalLaunch.OPENED -> Unit
                        BrowserExternalLaunch.NO_APP -> throw ActivityNotFoundException()
                        BrowserExternalLaunch.PERMISSION_DENIED -> throw SecurityException()
                    }
                }
            }
            assertEquals(outcome, openExternalLink(context, target))
            assertEquals(1, calls)
        }
    }
}

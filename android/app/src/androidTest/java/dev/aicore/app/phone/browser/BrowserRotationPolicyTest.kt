package dev.aicore.app.phone.browser

import android.content.ComponentName
import android.content.pm.ActivityInfo
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

/** Inspect the merged package policy without starting the browser or changing device settings. */
@RunWith(AndroidJUnit4::class)
class BrowserRotationPolicyTest {
    @Suppress("DEPRECATION")
    @Test
    fun browserAndInstalledWebAppsRespectUserRotationAndRetainResizeConfiguration() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val retained = ActivityInfo.CONFIG_ORIENTATION or ActivityInfo.CONFIG_SCREEN_SIZE
        for (name in listOf("dev.aicore.app.phone.PhoneActivity",
            "dev.aicore.app.phone.browser.InstalledWebAppActivity")) {
            val info = context.packageManager.getActivityInfo(ComponentName(context, name), 0)
            // USER lets Android honor its auto-rotation/rotation-lock policy, unlike SENSOR.
            assertEquals(name, ActivityInfo.SCREEN_ORIENTATION_USER, info.screenOrientation)
            assertEquals(name, retained, info.configChanges and retained)
        }
    }
}

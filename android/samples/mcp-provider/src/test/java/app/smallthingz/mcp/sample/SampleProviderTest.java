package app.smallthingz.mcp.sample;

import android.content.SharedPreferences;
import android.content.pm.ApplicationInfo;
import android.os.Looper;
import android.window.OnBackInvokedCallback;
import java.time.Duration;
import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.android.controller.ServiceController;
import org.robolectric.annotation.Config;
import org.robolectric.util.ReflectionHelpers;

import static app.smallthingz.mcp.sample.SampleSettings.SHOW_DETAILS;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNotSame;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.robolectric.Shadows.shadowOf;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 36)
public final class SampleProviderTest {
    @Test
    public void dialogResultDistinguishesRepeatAndPlatformBackClosesDialog() throws Exception {
        ActivityController<MainActivity> controller = Robolectric.buildActivity(MainActivity.class)
                .setup().visible().topActivityResumed(true);
        MainActivity activity = controller.get();
        ApplicationInfo applicationInfo = activity.getApplicationInfo();
        int originalFlags = ReflectionHelpers.getField(applicationInfo, "privateFlagsExt");
        try {
            // Model the opt-in from the sample's merged manifest in Robolectric's ApplicationInfo.
            int enableBack = ReflectionHelpers.getStaticField(
                    ApplicationInfo.class, "PRIVATE_FLAG_EXT_ENABLE_ON_BACK_INVOKED_CALLBACK");
            ReflectionHelpers.setField(applicationInfo, "privateFlagsExt", originalFlags | enableBack);
            Object viewRoot = ReflectionHelpers.callInstanceMethod(activity.getWindow().getDecorView(), "getViewRootImpl");
            assertNotNull(viewRoot);
            // Deliver the window-manager visibility event so Robolectric runs the decor attachment traversal.
            ReflectionHelpers.callInstanceMethod(viewRoot, "dispatchAppVisibility",
                    ReflectionHelpers.ClassParameter.from(boolean.class, true));
            controller.windowFocusChanged(true);
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(64));
            Object dispatcher = ReflectionHelpers.callInstanceMethod(viewRoot, "getOnBackInvokedDispatcher");
            assertSame("PhoneWindow forwards to the attached dispatcher", dispatcher,
                    ReflectionHelpers.getField(activity.getOnBackInvokedDispatcher(), "mActualDispatcher"));
            assertTrue("Predictive Back opt-in is active",
                    ReflectionHelpers.callInstanceMethod(dispatcher, "isOnBackInvokedCallbackEnabled"));
            OnBackInvokedCallback defaultBack = topBackCallback(dispatcher);
            assertEquals("shown", dialogState(activity));
            assertTrue(activity.hasWindowFocus());
            assertEquals("already_showing", dialogState(activity));

            OnBackInvokedCallback dialogBack = topBackCallback(dispatcher);
            assertNotNull(dialogBack);
            assertNotSame(defaultBack, dialogBack);
            dialogBack.onBackInvoked();
            assertFalse(activity.isFinishing());
            assertSame(defaultBack, topBackCallback(dispatcher));

            assertEquals("shown", dialogState(activity));
            OnBackInvokedCallback reopenedBack = topBackCallback(dispatcher);
            assertNotNull(reopenedBack);
            assertNotSame(dialogBack, reopenedBack);
            dialogBack.onBackInvoked();
            assertEquals("already_showing", dialogState(activity));
            reopenedBack.onBackInvoked();
            assertSame(defaultBack, topBackCallback(dispatcher));
        } finally {
            ReflectionHelpers.setField(applicationInfo, "privateFlagsExt", originalFlags);
            controller.pause().stop().destroy();
        }
    }

    private static OnBackInvokedCallback topBackCallback(Object dispatcher) {
        return ReflectionHelpers.callInstanceMethod(dispatcher, "getTopCallback");
    }

    @Test
    public void statusReadsTheLatestSettingAndReportsReadFailure() throws Exception {
        ServiceController<SampleProviderService> controller = Robolectric.buildService(SampleProviderService.class)
                .create();
        try {
            SampleProviderService service = controller.get();
            SharedPreferences settings = SampleSettings.preferences(service);
            assertFalse(service.readStatus().getJSONObject("structuredContent").getBoolean(SHOW_DETAILS));

            assertTrue(SampleSettings.save(settings, true));
            assertTrue(service.readStatus().getJSONObject("structuredContent").getBoolean(SHOW_DETAILS));

            SampleSettings.updateLocally(settings, false);
            assertFalse(service.readStatus().getJSONObject("structuredContent").getBoolean(SHOW_DETAILS));

            assertTrue(settings.edit().putString(SHOW_DETAILS, "invalid").commit());
            JSONObject failure = service.readStatus();
            assertTrue(failure.getBoolean("isError"));
            assertEquals("settings_read_failed", failure.getJSONObject("structuredContent").getString("code"));
        } finally {
            controller.destroy();
        }
    }

    private static String dialogState(MainActivity activity) throws Exception {
        return SampleProviderService.openStatusDialog(activity).getJSONObject("structuredContent").getString("state");
    }
}

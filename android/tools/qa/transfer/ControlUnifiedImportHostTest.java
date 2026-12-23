package dev.aicore.app.phone;

import android.app.Application;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.Implementation;
import org.robolectric.annotation.Implements;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 36, application = Application.class, shadows = ControlUnifiedImportHostTest.StoppedBridge.class)
public class ControlUnifiedImportHostTest extends ControlUnifiedImportTest {
    @Implements(value = PhoneBridgeNative.class, isInAndroidSdk = false)
    public static class StoppedBridge {
        @Implementation protected static void __staticInitializer__() {}
        @Implementation protected static boolean isRunning() { return false; }
        @Implementation protected static synchronized boolean withToolDataLock(Runnable work) {
            work.run();
            return true;
        }
    }
}

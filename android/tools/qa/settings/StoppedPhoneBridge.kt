package dev.aicore.app.phone

import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements

/** The Settings transaction checks listener admission before replacing a local controller. */
@Implements(className = "dev.aicore.app.phone.PhoneBridgeNative", isInAndroidSdk = false)
class StoppedPhoneBridge {
    companion object {
        @JvmStatic @Implementation fun __staticInitializer__() {}
        @JvmStatic @Implementation fun isRunning() = false
    }
}

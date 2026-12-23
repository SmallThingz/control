package app.smallthingz.injector

import org.junit.Assert.assertEquals
import org.junit.Test

class AutomationsNotificationRecoveryTest {
    @Test fun recoveryPrioritizesAppPermissionAndOnlyOffersChannelForEnabledLaunches() {
        assertEquals(LaunchNotificationRecovery.CHANNEL, launchNotificationRecovery(true, true, true))
        assertEquals(LaunchNotificationRecovery.APP, launchNotificationRecovery(true, false, true))
        assertEquals(LaunchNotificationRecovery.APP, launchNotificationRecovery(true, false, false))
        assertEquals(LaunchNotificationRecovery.NONE, launchNotificationRecovery(true, true, false))
        assertEquals(LaunchNotificationRecovery.NONE, launchNotificationRecovery(false, true, true))
        assertEquals(LaunchNotificationRecovery.NONE, launchNotificationRecovery(false, false, true))
    }
}

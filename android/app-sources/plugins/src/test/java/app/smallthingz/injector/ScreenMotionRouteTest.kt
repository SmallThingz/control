package app.smallthingz.injector

import org.junit.Assert.*
import org.junit.Test

class ScreenMotionRouteTest {
    @Test fun settingsAndSetupHaveDifferentMotionDespiteSharingAnActivity() {
        assertEquals(ScreenMotionRoute.SETTINGS_REVEAL, screenMotionRoute(name("PermissionsActivity"), false))
        assertEquals(ScreenMotionRoute.BOTTOM_PANEL, screenMotionRoute(name("PermissionsActivity"), true))
    }

    @Test fun everyOwnPageHasAnExplicitRouteIndependentOfModelStateOrSourceAvailability() {
        for (page in listOf("PluginCatalogActivity", "PluginDetailActivity", "IntegrationsActivity", "AutomationsActivity")) {
            assertEquals(page, ScreenMotionRoute.BOTTOM_PANEL, screenMotionRoute(name(page), false))
        }
        assertEquals(ScreenMotionRoute.END_PANEL, screenMotionRoute(name("PluginIncidentsActivity"), false))
        // Loading/empty/error/success all keep these Activity identities, rather than choosing motion by rows.
        assertNull(screenMotionRoute(name("MainActivity"), false))
        assertNull(screenMotionRoute(name("ControlConsentActivity"), false))
        assertNull(screenMotionRoute("foreign.PermissionsActivity", false))
        assertNull(screenMotionRoute(null, false))
    }

    @Test fun snapshotsAllocateAtMostTwoMiBEvenForExtremeOrNarrowViewports() {
        val cap = 512 * 1024
        for ((w, h) in listOf(360 to 504, 1080 to 2400, 3840 to 2160,
            Int.MAX_VALUE to 1, 1 to Int.MAX_VALUE, Int.MAX_VALUE to Int.MAX_VALUE)) {
            val (actualW, actualH) = requireNotNull(screenSnapshotSize(w, h, cap))
            assertTrue(actualW > 0 && actualH > 0)
            assertTrue(actualW.toLong() * actualH * 4 <= 2 * 1024 * 1024)
        }
        assertEquals(360 to 504, screenSnapshotSize(360, 504, cap))
        assertNull(screenSnapshotSize(0, 504, cap))
        assertNull(screenSnapshotSize(360, -1, cap))
        assertNull(screenSnapshotSize(360, 504, 0))
    }

    private fun name(simple: String) = "app.smallthingz.injector.$simple"
}
